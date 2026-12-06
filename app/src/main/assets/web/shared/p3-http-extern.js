/**
 * P3 (06.12.2026): Einstellungen der Regel-Aktion „HTTP an fremde Adresse“.
 * GET/POST /api/automations/http-extern. Ab Werk aus. Nur Rechnernamen aus der Liste,
 * nur https. Eine Kopfzeile (z. B. Authorization) wird nur gesetzt oder gelöscht, nie angezeigt.
 */
(function () {
    'use strict';
    const API = '/api/automations/http-extern';

    function t(key, rueckfall) {
        try {
            if (window.BYD && BYD.i18n && typeof BYD.i18n.t === 'function') {
                const v = BYD.i18n.t(key);
                if (v && v !== key) return v;
            }
        } catch (_) {}
        return rueckfall;
    }

    function toast(text, art) {
        try { if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(text, art || 'info'); } catch (_) {}
    }

    function el(tag, attrs, kinder) {
        const e = document.createElement(tag);
        if (attrs) Object.keys(attrs).forEach(function (k) {
            if (k === 'text') e.textContent = attrs[k];
            else if (k === 'class') e.className = attrs[k];
            else e.setAttribute(k, attrs[k]);
        });
        (kinder || []).forEach(function (c) { if (c) e.appendChild(c); });
        return e;
    }

    async function senden(daten) {
        const r = await fetch(API, {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(daten), cache: 'no-store'
        });
        const j = await r.json().catch(function () { return {}; });
        if (!r.ok || !j.ok) throw new Error(j.grund || ('http_' + r.status));
        return j;
    }

    function zeichnen(mount, stand) {
        mount.innerHTML = '';
        const schalter = el('input', { type: 'checkbox', id: 'p3HttpAktiv' });
        schalter.checked = !!stand.aktiv;
        schalter.addEventListener('change', async function () {
            if (schalter.checked && !window.confirm(t('p3.http_einschalten_frage',
                'Regeln dürfen dann Daten an die Adressen aus deiner Liste schicken. Einschalten?'))) {
                schalter.checked = false;
                return;
            }
            try { zeichnen(mount, await senden({ aktiv: schalter.checked })); }
            catch (e) { schalter.checked = !schalter.checked; toast(t('p3.http_fehler', 'Konnte nicht speichern.'), 'error'); }
        });
        const kopf = el('div', { class: 'setting-row' }, [
            el('div', { class: 'setting-info' }, [
                el('div', { class: 'setting-name', text: t('p3.http_titel', 'HTTP an fremde Adressen') }),
                el('div', { class: 'setting-desc', text: t('p3.http_erklaerung',
                    'Erlaubt der Aktion „HTTP an fremde Adresse“, Anfragen an die Rechner unten zu schicken. Nur https, nichts ins eigene Netz. Ab Werk aus.') })
            ]),
            el('div', { class: 'setting-control' }, [
                el('label', { class: 'toggle-switch' }, [schalter, el('span', { class: 'toggle-slider' })])
            ])
        ]);
        mount.appendChild(kopf);

        const liste = el('div', { class: 'p3-http-ziele' });
        (stand.ziele || []).forEach(function (z) {
            const zeile = el('div', { class: 'setting-row' }, [
                el('div', { class: 'setting-info' }, [
                    el('div', { class: 'setting-name', text: z.host }),
                    el('div', { class: 'setting-desc', text: z.kopfGesetzt
                        ? t('p3.http_kopf_gesetzt', 'Kopfzeile gespeichert') + ' (' + (z.kopfName || '') + ')'
                        : t('p3.http_kopf_keiner', 'Ohne Kopfzeile') })
                ])
            ]);
            const knopfKopf = el('button', { class: 'btn btn-secondary', type: 'button',
                text: z.kopfGesetzt ? t('p3.http_kopf_loeschen', 'Kopfzeile löschen') : t('p3.http_kopf_setzen', 'Kopfzeile setzen') });
            knopfKopf.addEventListener('click', async function () {
                try {
                    if (z.kopfGesetzt) {
                        zeichnen(mount, await senden({ kopf: { host: z.host, loeschen: true } }));
                    } else {
                        const wert = window.prompt(t('p3.http_kopf_frage', 'Wert für „Authorization“ (wird verschlüsselt gespeichert und nie wieder angezeigt):'), '');
                        if (!wert) return;
                        zeichnen(mount, await senden({ kopf: { host: z.host, name: 'Authorization', wert: wert } }));
                    }
                } catch (e) { toast(t('p3.http_fehler', 'Konnte nicht speichern.'), 'error'); }
            });
            const knopfWeg = el('button', { class: 'btn btn-secondary', type: 'button', text: t('p3.http_ziel_entfernen', 'Entfernen') });
            knopfWeg.addEventListener('click', async function () {
                const rest = (stand.ziele || []).map(function (x) { return x.host; }).filter(function (h) { return h !== z.host; });
                try { zeichnen(mount, await senden({ ziele: rest })); }
                catch (e) { toast(t('p3.http_fehler', 'Konnte nicht speichern.'), 'error'); }
            });
            zeile.appendChild(el('div', { class: 'setting-control' }, [knopfKopf, knopfWeg]));
            liste.appendChild(zeile);
        });
        mount.appendChild(liste);

        const eingabe = el('input', { type: 'text', class: 'form-input', maxlength: '253',
            placeholder: t('p3.http_ziel_platzhalter', 'z. B. hooks.beispiel.org') });
        const knopfNeu = el('button', { class: 'btn btn-primary', type: 'button', text: t('p3.http_ziel_hinzu', 'Ziel hinzufügen') });
        knopfNeu.addEventListener('click', async function () {
            const h = (eingabe.value || '').trim().toLowerCase();
            if (!h) return;
            const alle = (stand.ziele || []).map(function (x) { return x.host; });
            if (alle.indexOf(h) < 0) alle.push(h);
            try { zeichnen(mount, await senden({ ziele: alle })); }
            catch (e) { toast(t('p3.http_ziel_ungueltig', 'Nur ein Rechnername wie hooks.beispiel.org, keine IP, kein eigenes Netz.'), 'error'); }
        });
        mount.appendChild(el('div', { class: 'setting-row' }, [eingabe, knopfNeu]));
    }

    async function laden() {
        const mount = document.getElementById('p3HttpExternMount');
        if (!mount) return;
        try {
            const r = await fetch(API, { cache: 'no-store' });
            const j = await r.json();
            if (!r.ok || !j.ok) { mount.hidden = true; return; }
            zeichnen(mount, j);
        } catch (e) {
            mount.hidden = true;
        }
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', laden);
    else laden();
})();
