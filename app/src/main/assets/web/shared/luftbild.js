/**
 * Panoptes — Luftbild für die Karte (0.1.43.53): Orthofoto von basemap.at (Länder und Stadt Wien, CC BY 4.0), nur Österreich.
 *
 * Nur zusätzlich zur Community-Karte, ab Werk aus. Beim ersten Einschalten steht da, wer die Bilder liefert und was der
 * Anbieter sieht (Datenschutz Regel Nr. 2). Jenseits der Grenze liefert basemap.at weiße Flächen: Kacheln an der Grenze
 * werden zugeschnitten, Kacheln ganz außerhalb gar nicht erst angefragt. Native Karte: Luftbild.java, gleiche Rechnung.
 *
 *   PanoptesLuftbild.einrichten(api, el)   Knopf und gemerkter Stand (panoptes-map.js, nur Quelle „panoptes“)
 *   PanoptesLuftbild.rechnen               reiner Rechenteil (Tests)
 * ES5 (WebView 74).
 */
(function () {
    'use strict';

    // maps1/maps2 aus der amtlichen Beschreibung gibt es im DNS nicht mehr (25.12.2026)
    var KACHELN = 'https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/normal/google3857/';
    var GRENZE = [9.53, 46.37, 17.17, 49.03];
    var MIN_ZOOM = 9, MAX_ZOOM = 19;       // Zoom 20 gibt es nur in einzelnen Städten
    var KEY = 'pn-map-luftbild', ERKLAERT = 'pn-map-luftbild-erklaert';
    var QUELLE = 'pn-luftbild';
    var LEER = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNgYGBgAAAABQABeqhXUAAAAABJRU5ErkJggg==';

    var DE = {
        knopf: 'Luftbild', an: 'Luftbild einschalten', aus: 'Luftbild ausschalten',
        titel: 'Luftbild von basemap.at',
        text: 'Die Luftbilder kommen direkt von basemap.at, einem Dienst der österreichischen Länder. Der Anbieter sieht deine IP-Adresse und den Kartenausschnitt, also ungefähr, wo dein Auto steht. Luftbilder brauchen mehr Datenvolumen als die normale Karte und gibt es nur für Österreich.',
        zeigen: 'Luftbild zeigen', abbrechen: 'Abbrechen', nennung: 'Datenquelle:'
    };
    function T(k) {
        var key = 'luftbild.' + k;
        if (window.BYD && BYD.i18n && typeof BYD.i18n.t === 'function') {
            var v = BYD.i18n.t(key);
            if (v && v !== key) return v;
        }
        return DE[k];
    }

    // ---------------------------------------------------------------- Rechnen
    // Punkt in Anteilen der Weltkarte (0..1), wie das Kachelraster
    function mx(lng) { return (lng + 180) / 360; }
    function my(lat) { var s = Math.sin(lat * Math.PI / 180); return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI); }

    /** [[lng,lat,lng,lat,…],…] → Ringe in Weltanteilen */
    function ringe(roh) {
        return roh.map(function (r) {
            var a = [];
            for (var i = 0; i < r.length; i += 2) a.push(mx(r[i]), my(r[i + 1]));
            return a;
        });
    }

    /** 'innen' | 'aussen' | 'rand' (die Grenze berührt das Rechteck um eine Strecke; im Zweifel „rand“) */
    function lage(R, z, x, y) {
        var n = Math.pow(2, z), x0 = x / n, x1 = (x + 1) / n, y0 = y / n, y1 = (y + 1) / n, cx = (x0 + x1) / 2, cy = (y0 + y1) / 2, drin = false;
        for (var k = 0; k < R.length; k++) {
            var r = R[k], ax = r[r.length - 2], ay = r[r.length - 1];
            for (var i = 0; i < r.length; i += 2) {
                var bx = r[i], by = r[i + 1];
                if (Math.min(ax, bx) <= x1 && Math.max(ax, bx) >= x0 && Math.min(ay, by) <= y1 && Math.max(ay, by) >= y0) return 'rand';
                if ((ay > cy) !== (by > cy) && cx < (bx - ax) * (cy - ay) / (by - ay) + ax) drin = !drin;
                ax = bx; ay = by;
            }
        }
        return drin ? 'innen' : 'aussen';
    }

    // Sutherland-Hodgman gegen eine Seite; punkte = [x,y,…] in Bildpunkten der Kachel
    function seite(p, achse, wert, unten) {
        var aus = [], n = p.length;
        if (!n) return aus;
        var ax = p[n - 2], ay = p[n - 1];
        for (var i = 0; i < n; i += 2) {
            var bx = p[i], by = p[i + 1], a = achse ? ay : ax, b = achse ? by : bx;
            var aIn = unten ? a >= wert : a <= wert, bIn = unten ? b >= wert : b <= wert;
            if (aIn !== bIn) { var t = (wert - a) / (b - a); aus.push(ax + (bx - ax) * t, ay + (by - ay) * t); }
            if (bIn) aus.push(bx, by);
            ax = bx; ay = by;
        }
        return aus;
    }

    /** Österreich als Vielecke in Bildpunkten der Kachel (0..256, mit 8 Punkten Rand abgeschnitten) */
    function vielecke(R, z, x, y) {
        var n = Math.pow(2, z);
        return R.map(function (r) {
            var p = [];
            for (var i = 0; i < r.length; i += 2) p.push((r[i] * n - x) * 256, (r[i + 1] * n - y) * 256);
            return seite(seite(seite(seite(p, 0, -8, true), 0, 264, false), 1, -8, true), 1, 264, false);
        }).filter(function (p) { return p.length >= 6; });
    }

    // ---------------------------------------------------------------- Kacheln
    var grenzePromise = null;
    function grenze() {
        if (!grenzePromise) {
            grenzePromise = fetch('../shared/oesterreich-grenze.json').then(function (r) {
                if (!r.ok) throw new Error('grenze ' + r.status);
                return r.json();
            }).then(function (d) { return ringe(d.ringe); });
            grenzePromise.catch(function () { grenzePromise = null; });
        }
        return grenzePromise;
    }
    function leer() {
        var s = atob(LEER), b = new Uint8Array(s.length);
        for (var i = 0; i < s.length; i++) b[i] = s.charCodeAt(i);
        return b.buffer;
    }
    function puffer(blob) { return new Response(blob).arrayBuffer(); }
    function zuschneiden(blob, V) {
        return createImageBitmap(blob).then(function (bild) {
            var c = document.createElement('canvas');
            c.width = c.height = 256;
            var g = c.getContext('2d');
            g.beginPath();
            V.forEach(function (p) {
                g.moveTo(p[0], p[1]);
                for (var i = 2; i < p.length; i += 2) g.lineTo(p[i], p[i + 1]);
                g.closePath();
            });
            g.clip('evenodd');
            g.drawImage(bild, 0, 0, 256, 256);
            if (bild.close) bild.close();
            return new Promise(function (ok, nein) {
                c.toBlob(function (b) { if (b) ok(b); else nein(new Error('png')); }, 'image/png');
            });
        }).then(puffer);
    }
    function kachel(params, abbruch) {
        var t = params.url.slice(params.url.indexOf('://') + 3).split('/'), z = +t[0], y = +t[1], x = +t[2];
        return grenze().then(function (R) {
            var l = lage(R, z, x, y);
            if (l === 'aussen') return { data: leer() };
            return fetch(KACHELN + z + '/' + y + '/' + x + '.jpeg',
                { signal: abbruch && abbruch.signal, credentials: 'omit', referrerPolicy: 'no-referrer' }).then(function (r) {
                if (r.status === 404) return { data: leer() };
                if (!r.ok) throw new Error('luftbild ' + r.status);
                return r.blob().then(function (b) { return l === 'innen' ? puffer(b) : zuschneiden(b, vielecke(R, z, x, y)); })
                    .then(function (d) { return { data: d, cacheControl: r.headers.get('Cache-Control'), expires: r.headers.get('Expires') }; });
            });
        });
    }

    // ---------------------------------------------------------------- Karte
    function lies(k) { try { return localStorage.getItem(k) === '1'; } catch (e) { return false; } }
    function merke(k, an) { try { localStorage.setItem(k, an ? '1' : '0'); } catch (e) {} }

    function ersteLinie(map) {
        var l = map.getStyle().layers || [];
        for (var i = 0; i < l.length; i++) if (l[i].type === 'line' || l[i].type === 'symbol') return l[i].id;
        return undefined;
    }

    function setzen(api, an) {
        var map = api.map;
        if (!map) return;
        api.luftbild = !!an;
        if (an && !map.getLayer(QUELLE)) {
            if (!window.__panoptesLuftbild) {
                window.maplibregl.addProtocol('pnluft', kachel);
                window.__panoptesLuftbild = true;
            }
            var vor = ersteLinie(map);
            if (!map.getSource(QUELLE)) {
                map.addSource(QUELLE, { type: 'raster', tiles: ['pnluft://{z}/{y}/{x}'], tileSize: 256, minzoom: MIN_ZOOM, maxzoom: MAX_ZOOM, bounds: GRENZE });
            }
            map.addLayer({ id: QUELLE, type: 'raster', source: QUELLE, minzoom: MIN_ZOOM }, vor);
            // Gebäudeflächen unter das Bild: in Österreich verdeckt, jenseits der Grenze bleiben sie sichtbar
            if (map.getLayer('buildings-flat')) { api._gebaeudeVor = nach(map, 'buildings-flat'); map.moveLayer('buildings-flat', QUELLE); }
        } else if (!an && map.getLayer(QUELLE)) {
            map.removeLayer(QUELLE);
            map.removeSource(QUELLE);
            if (map.getLayer('buildings-flat') && api._gebaeudeVor && map.getLayer(api._gebaeudeVor)) map.moveLayer('buildings-flat', api._gebaeudeVor);
        }
        // Straßen durchscheinend, damit man das Bild darunter sieht; null = Wert aus dem Stil
        (map.getStyle().layers || []).forEach(function (l) {
            if (/^(roads-|rail)/.test(l.id) && l.type === 'line') {
                if (an && !(l.id in api._deckkraft)) api._deckkraft[l.id] = map.getPaintProperty(l.id, 'line-opacity');
                map.setPaintProperty(l.id, 'line-opacity', an ? 0.5 : (api._deckkraft[l.id] === undefined ? null : api._deckkraft[l.id]));
            }
        });
        api.setMode(api.mode, false, true);       // 3D-Gebäude passend ein- oder ausblenden
        if (api._luftNennung) api._luftNennung.style.display = an ? '' : 'none';
    }
    function nach(map, id) {
        var l = map.getStyle().layers || [];
        for (var i = 0; i < l.length - 1; i++) if (l[i].id === id) return l[i + 1].id;
        return null;
    }

    function erklaeren(el, weiter) {
        var alt = el.querySelector('.pn-luft-box');
        if (alt) alt.parentNode.removeChild(alt);
        var box = document.createElement('div'), h = document.createElement('h3'), p = document.createElement('p');
        box.className = 'pn-luft-box';
        box.setAttribute('role', 'dialog');
        box.setAttribute('aria-label', T('titel'));
        h.textContent = T('titel');
        p.textContent = T('text');
        box.appendChild(h); box.appendChild(p);
        function knopf(k, fn) {
            var b = document.createElement('button');
            b.type = 'button'; b.className = 'pn-luft-' + k; b.textContent = T(k);
            b.onclick = function () { el.removeChild(box); fn(); };
            box.appendChild(b);
            return b;
        }
        var ja = knopf('zeigen', weiter);
        knopf('abbrechen', function () {});
        ['mousedown', 'touchstart', 'wheel', 'click', 'dblclick'].forEach(function (t) {
            box.addEventListener(t, function (e) { e.stopPropagation(); }, false);
        });
        el.appendChild(box);
        ja.focus();
    }

    function Knopf(api, el) { this.api = api; this.el = el; }
    Knopf.prototype.onAdd = function () {
        var self = this, box = document.createElement('div'), b = document.createElement('button');
        box.className = 'maplibregl-ctrl maplibregl-ctrl-group pn-luft-ctrl';
        b.type = 'button';
        b.className = 'pn-luft-btn';
        b.innerHTML = '<svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" aria-hidden="true">' +
            '<path d="M12 3l9 5-9 5-9-5z"/><path d="M3 12.5l9 5 9-5"/><path d="M3 17l9 5 9-5"/></svg>';
        b.onclick = function () {
            var an = !self.api.luftbild;
            function los() { merke(KEY, an); setzen(self.api, an); self.sync(); }
            if (an && !lies(ERKLAERT)) erklaeren(self.el, function () { merke(ERKLAERT, true); los(); });
            else los();
        };
        box.appendChild(b);
        this.btn = b; this.box = box;
        this.sync();
        return box;
    };
    Knopf.prototype.sync = function () {
        var an = !!this.api.luftbild;
        this.btn.title = T(an ? 'aus' : 'an');
        this.btn.setAttribute('aria-label', T('knopf'));
        this.btn.setAttribute('aria-pressed', an ? 'true' : 'false');
    };
    Knopf.prototype.onRemove = function () { if (this.box.parentNode) this.box.parentNode.removeChild(this.box); };

    // Namensnennung, solange das Luftbild an ist, immer sichtbar (Bedingung von basemap.at)
    function Nennung(api) { this.api = api; }
    Nennung.prototype.onAdd = function () {
        var d = document.createElement('div'), a = document.createElement('a');
        d.className = 'maplibregl-ctrl pn-luft-nennung';
        d.textContent = T('nennung') + ' ';
        a.href = 'https://basemap.at'; a.target = '_blank'; a.rel = 'noopener'; a.textContent = 'basemap.at';
        d.appendChild(a);
        d.style.display = 'none';
        this.api._luftNennung = this.d = d;
        return d;
    };
    Nennung.prototype.onRemove = function () { if (this.d.parentNode) this.d.parentNode.removeChild(this.d); };

    function einrichten(api, el) {
        api._deckkraft = {};
        api.map.addControl(new Nennung(api), 'bottom-left');
        var k = new Knopf(api, el);
        api.map.addControl(k, 'top-right');
        if (lies(KEY) && lies(ERKLAERT)) { setzen(api, true); k.sync(); }
    }

    window.PanoptesLuftbild = { einrichten: einrichten, KACHELN: KACHELN, kachel: kachel, rechnen: { ringe: ringe, lage: lage, vielecke: vielecke } };
})();
