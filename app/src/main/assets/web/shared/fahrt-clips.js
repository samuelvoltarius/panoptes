/*
 * 0.1.43.30 (Handy-App komplett, 05.12.): Fahrtenbuch → Aufnahmen dieser Fahrt.
 *
 * In der Fahrt-Ansicht stehen darunter die Aufnahmen, die während dieser Fahrt entstanden sind (Beginn bis zwei Minuten
 * vor der Abfahrt, damit ein laufender Abschnitt mitzählt, bis eine Minute nach dem Ende). Quelle ist die vorhandene
 * Aufnahmen-Liste `/api/recordings?date=…` je Tag der Fahrt; nichts Neues wird gespeichert. Tipp auf eine Aufnahme spielt
 * sie direkt hier ab (`/video/id/…`), ein zweiter Tipp schließt sie wieder.
 */
(function () {
    'use strict';

    var VOR_MS = 2 * 60 * 1000, NACH_MS = 60 * 1000, MAX = 60;

    function t(k, v, d) {
        var s = window.BYD && BYD.i18n ? BYD.i18n.t(k, v) : null;
        return s && s !== k ? s : d;
    }

    function tag(ms) {
        var d = new Date(ms);
        var m = d.getMonth() + 1, g = d.getDate();
        return d.getFullYear() + '-' + (m < 10 ? '0' : '') + m + '-' + (g < 10 ? '0' : '') + g;
    }

    /** Tage (yyyy-MM-dd, lokal) von [von] bis [bis], höchstens drei. */
    function tage(von, bis) {
        var l = [], d = new Date(von);
        d.setHours(12, 0, 0, 0);
        while (l.length < 3) {
            var k = tag(d.getTime());
            if (l.indexOf(k) < 0) l.push(k);
            if (k === tag(bis)) break;
            d.setDate(d.getDate() + 1);
        }
        return l;
    }

    /** Aufnahmen, die in die Fahrt fallen (neueste zuletzt), ohne doppelte. */
    function passend(liste, von, bis) {
        var gesehen = {}, aus = [];
        (liste || []).forEach(function (r) {
            var ts = Number(r && r.timestamp);
            var id = r && r.id;
            if (!id || !/^[0-9a-f]{32}$/.test(id) || gesehen[id] || !isFinite(ts)) return;
            if (ts < von - VOR_MS || ts > bis + NACH_MS) return;
            gesehen[id] = true;
            aus.push(r);
        });
        aus.sort(function (a, b) { return a.timestamp - b.timestamp; });
        return aus.slice(0, MAX);
    }

    function art(r) {
        var ty = String(r.type || '').toLowerCase();
        if (ty === 'sentry' || ty === 'proximity') return t('trip.fahrt_clips.waechter', null, 'Wächter-Aufnahme');
        if (ty === 'ereignis' || ty === 'event') return t('trip.fahrt_clips.ereignis', null, 'Vollbremsung oder Stoß');
        return t('trip.fahrt_clips.fahrt', null, 'Fahrt-Aufnahme');
    }

    var lauf = 0;

    function kasten() {
        var k = document.getElementById('detailFahrtClips');
        if (k) return k;
        var detail = document.getElementById('tripDetail');
        if (!detail) return null;
        k = document.createElement('div');
        k.id = 'detailFahrtClips';
        k.className = 'detail-section';
        k.style.cssText = 'margin-top:16px;';
        detail.appendChild(k);
        return k;
    }

    function leeren() {
        lauf++;
        var k = document.getElementById('detailFahrtClips');
        if (!k) return;
        k.querySelectorAll('video').forEach(function (v) { try { v.pause(); } catch (e) { /* egal */ } });
        k.textContent = '';
    }

    function zeile(r, lang) {
        var z = document.createElement('button');
        z.type = 'button';
        z.className = 'fahrt-clip';
        z.style.cssText = 'display:flex;align-items:center;gap:12px;width:100%;padding:8px;margin-top:6px;border:1px solid var(--border-color,#333);'
            + 'border-radius:10px;background:var(--bg-card,transparent);color:var(--text-primary);text-align:left;cursor:pointer;';
        var bild = document.createElement('img');
        bild.alt = '';
        bild.loading = 'lazy';
        bild.src = '/thumb/id/' + r.id;
        bild.style.cssText = 'width:96px;height:54px;object-fit:cover;border-radius:6px;background:#000;flex:none;';
        bild.onerror = function () { bild.style.visibility = 'hidden'; };
        var text = document.createElement('div');
        var zeit = document.createElement('div');
        zeit.style.cssText = 'font-weight:600;';
        zeit.textContent = new Date(r.timestamp).toLocaleTimeString(lang, { hour: '2-digit', minute: '2-digit' });
        var was = document.createElement('div');
        was.style.cssText = 'font-size:14px;color:var(--text-muted);';
        was.textContent = art(r);
        text.appendChild(zeit);
        text.appendChild(was);
        z.appendChild(bild);
        z.appendChild(text);
        var offen = null;
        z.onclick = function () {
            if (offen) {
                try { offen.pause(); } catch (e) { /* egal */ }
                offen.remove();
                offen = null;
                return;
            }
            offen = document.createElement('video');
            offen.controls = true;
            offen.playsInline = true;
            offen.preload = 'metadata';
            offen.src = '/video/id/' + r.id;
            offen.style.cssText = 'width:100%;margin-top:6px;border-radius:8px;background:#000;';
            z.insertAdjacentElement('afterend', offen);
        };
        return z;
    }

    async function zeigen(trip, nochAktuell) {
        leeren();
        var meinLauf = lauf;
        var von = Number(trip && (trip.startTime || trip.start_time));
        var bis = Number(trip && (trip.endTime || trip.end_time));
        var k = kasten();
        if (!k || !isFinite(von) || !isFinite(bis) || bis < von) return;
        var kopf = document.createElement('div');
        kopf.style.cssText = 'font-size:15px;font-weight:600;color:var(--text-primary);';
        kopf.textContent = t('trip.fahrt_clips.titel', null, 'Aufnahmen dieser Fahrt');
        var stand = document.createElement('div');
        stand.style.cssText = 'font-size:14px;color:var(--text-muted);margin-top:4px;';
        stand.textContent = t('trip.fahrt_clips.laedt', null, 'Aufnahmen werden gesucht …');
        k.appendChild(kopf);
        k.appendChild(stand);
        var alle = [];
        try {
            var tt = tage(von - VOR_MS, bis + NACH_MS);
            for (var i = 0; i < tt.length; i++) {
                var r = await fetch('/api/recordings?date=' + tt[i] + '&pageSize=200');
                if (!r.ok) throw new Error('status ' + r.status);
                var j = await r.json();
                alle = alle.concat(Array.isArray(j.recordings) ? j.recordings : []);
            }
        } catch (e) {
            if (meinLauf !== lauf) return;
            stand.textContent = t('trip.fahrt_clips.fehler', null, 'Die Aufnahmen konnten gerade nicht geladen werden.');
            return;
        }
        if (meinLauf !== lauf || (typeof nochAktuell === 'function' && !nochAktuell())) return;
        var l = passend(alle, von, bis);
        if (!l.length) {
            stand.textContent = t('trip.fahrt_clips.keine', null, 'Während dieser Fahrt wurde nichts aufgenommen.');
            return;
        }
        stand.textContent = l.length === 1 ? t('trip.fahrt_clips.eine', null, '1 Aufnahme · antippen zum Abspielen')
            : t('trip.fahrt_clips.anzahl', { n: l.length }, l.length + ' Aufnahmen · antippen zum Abspielen');
        var lang = window.BYD && BYD.i18n && BYD.i18n.getLang ? BYD.i18n.getLang() : undefined;
        l.forEach(function (rec) { k.appendChild(zeile(rec, lang)); });
    }

    window.FahrtClips = { zeigen: zeigen, leeren: leeren, _passend: passend, _tage: tage };
})();
