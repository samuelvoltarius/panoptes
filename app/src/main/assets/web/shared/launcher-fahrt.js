/**
 * 0.1.43.52 Panoptes Launcher, Vorlage „Fahrt 3D“: Straße schräg von oben (links), flache Karte (rechts unten), 3D-Auto.
 *
 * - Eine Zeichenfläche, zwei Ausschnitte: dieselben Kachel-Netze einmal schräg, einmal senkrecht von oben. Das Auto kommt aus
 *   ev-card-3d.js (gleicher Katalog, gleiche Prüfung); für die Straße wird es einmal von hinten fotografiert.
 * - Gezeichnet wird NUR, was die Kartendaten belegen: Straßenflächen nach Art, Gebäude, Wasser, Grün, Straßennamen, die Route und
 *   Ampeln (eigene Ebene signals.pmtiles; nur der Ort, die Karte kennt keine Ampelfarbe). Fahrspuren, Abbiegepfeile und
 *   Zebrastreifen (spuren.pmtiles) nur dort, wo sie in OpenStreetMap eingetragen sind; sonst bleibt die Straße leer.
 * - Kartenquelle wie in den Einstellungen (community = eigene Vektorkacheln, osm = Rasterkacheln, keine = kein Netz). Kein stiller
 *   Wechsel auf eine andere Quelle. Der Kartendienst sieht wie bei der Panoptes-Karte nur die Kacheln der Umgebung.
 * - Leistung: kein Dauerlauf. Ein Bild entsteht nur, wenn sich Auto, Route, Zoom oder Kacheln ändern, höchstens `fps` je Sekunde;
 *   wird es zu langsam, sinken Bildrate und Auflösung, zuletzt meldet die Seite „fehler“ und der Launcher zeigt seine 2D-Ansicht.
 * - Rückmeldung nur über den Seitentitel („bereit“/„fehler“) und den Rückgabewert von fahrt.lese(). Keine Position im Protokoll.
 *
 * ES5 (BYD-WebView, Chromium 74). Reine Rechenteile stehen in PanoptesFahrtRechnen (im Test ohne Browser geprüft).
 */
(function (root) {
    'use strict';

    // ==================== Rechnen (ohne Browser prüfbar) ====================

    var ERDE = 40075016.686;
    var R = {};
    root.PanoptesFahrtRechnen = R;

    /** Breite/Länge → Mercator 0..1. */
    R.merk = function (lat, lng) {
        var s = Math.sin(lat * Math.PI / 180);
        return [lng / 360 + 0.5, 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)];
    };
    R.meterJeEinheit = function (lat) { return ERDE * Math.cos(lat * Math.PI / 180); };

    /** Polyline (1e6) → Float64Array [mx, my, …] in Mercator 0..1. */
    R.polyline = function (t) {
        var i = 0, la = 0, ln = 0, aus = [];
        function zahl() {
            var b, f = 1, r = 0;
            do { b = t.charCodeAt(i++) - 63; r += (b & 31) * f; f *= 32; } while (b >= 32 && i < t.length);
            return r % 2 ? -(r + 1) / 2 : r / 2;
        }
        while (i < t.length) { la += zahl(); ln += zahl(); var m = R.merk(la / 1e6, ln / 1e6); aus.push(m[0], m[1]); }
        return new Float64Array(aus);
    };

    /** Kürzester Weg zwischen zwei Winkeln in Grad (−180..180). */
    R.dreh = function (a, b) { return ((b - a) % 360 + 540) % 360 - 180; };

    /** Nächster Punkt auf dem Linienzug p=[x,z,…] zu (x,z), Teilstrecken von..bis: {i, t, d, x, z} oder null. */
    R.naechster = function (p, x, z, von, bis) {
        var best = null, n = p.length / 2 - 1;
        for (var i = Math.max(0, von || 0); i < Math.min(n, bis === undefined ? n : bis); i++) {
            var ax = p[2 * i], az = p[2 * i + 1], dx = p[2 * i + 2] - ax, dz = p[2 * i + 3] - az;
            var l = dx * dx + dz * dz;
            var t = l > 0 ? Math.max(0, Math.min(1, ((x - ax) * dx + (z - az) * dz) / l)) : 0;
            var qx = ax + t * dx, qz = az + t * dz, d = Math.sqrt((x - qx) * (x - qx) + (z - qz) * (z - qz));
            if (!best || d < best.d) best = { i: i, t: t, d: d, x: qx, z: qz };
        }
        return best;
    };

    /** Kurs (Grad, 0 = Nord, im Uhrzeigersinn) einer Richtung; z zeigt nach Süden. */
    R.kurs = function (dx, dz) { return (Math.atan2(dx, -dz) * 180 / Math.PI + 360) % 360; };

    /**
     * Auf welcher Straße steht das Auto? strassen = [{name, p}], höchstens [maxD] Meter entfernt, und fährt es, dann muss die
     * Straße ungefähr in Fahrtrichtung liegen (sonst würde an jeder Kreuzung die Querstraße gemeldet). null = keine belegt.
     */
    R.strasse = function (strassen, x, z, kurs, maxD) {
        var best = null;
        for (var i = 0; i < strassen.length; i++) {
            var s = strassen[i];
            if (s.k && (x < s.k[0] - maxD || x > s.k[2] + maxD || z < s.k[1] - maxD || z > s.k[3] + maxD)) continue;
            var q = R.naechster(s.p, x, z);
            if (!q || q.d > maxD) continue;
            var g = R.kurs(s.p[2 * q.i + 2] - s.p[2 * q.i], s.p[2 * q.i + 3] - s.p[2 * q.i + 1]);
            var ab = 0;
            if (kurs !== null && kurs !== undefined) {
                ab = Math.abs(R.dreh(kurs, g)); if (ab > 90) ab = 180 - ab;
                if (ab > 40) continue;
            }
            var wert = q.d + ab * 0.2;
            if (!best || wert < best.wert) best = { wert: wert, name: s.name || '', x: q.x, z: q.z, richtung: g };
        }
        return best;
    };

    /** Drosselung: mittlere Verspätung je Bild (ms) → nächste Stufe 0 (voll) … 2 (sparsam), 3 = aufgeben. */
    R.stufe = function (jetzt, spaetMs) {
        if (spaetMs > (jetzt === 2 ? 400 : 110)) return jetzt + 1;
        return jetzt;
    };

    /** Zoomstufe der Kacheln: schnell = größere Kacheln, weniger Einzelheiten. */
    R.kachelZoom = function (kmh, bisher) {
        if (kmh >= 95) return 14;
        if (kmh <= 80) return 15;
        return bisher || 15;
    };

    /** Kacheln um einen Punkt (Mercator 0..1) mit Halbmesser rM (Meter), nächste zuerst. */
    R.kacheln = function (mx, my, z, rM, meterJeEinheit) {
        var n = Math.pow(2, z), r = rM / meterJeEinheit * n, cx = mx * n, cy = my * n, aus = [];
        for (var x = Math.floor(cx - r); x <= Math.floor(cx + r); x++) {
            for (var y = Math.floor(cy - r); y <= Math.floor(cy + r); y++) {
                if (y < 0 || y >= n) continue;
                aus.push({ x: ((x % n) + n) % n, y: y, z: z, d: Math.abs(x + 0.5 - cx) + Math.abs(y + 0.5 - cy) });
            }
        }
        aus.sort(function (a, b) { return a.d - b.d; });
        return aus;
    };

    // ---------- Vektorkachel (Mapbox Vector Tile 2, eigener kleiner Leser) ----------

    function Leser(b, a, e) { this.b = b; this.i = a; this.e = e; }
    Leser.prototype.v = function () {
        var r = 0, f = 1, x;
        do { x = this.b[this.i++]; r += (x & 127) * f; f *= 128; } while (x >= 128 && this.i < this.e);
        return r;
    };
    Leser.prototype.ueber = function (art) {
        if (art === 0) this.v(); else if (art === 1) this.i += 8; else if (art === 2) { var n = this.v(); this.i += n; } else if (art === 5) this.i += 4;
        else throw new Error('mvt');
    };
    function text(b, a, e) {
        var s = '', i = a;
        while (i < e) {
            var c = b[i++];
            if (c > 239) { c = ((c & 7) << 18 | (b[i++] & 63) << 12 | (b[i++] & 63) << 6 | b[i++] & 63) - 65536; s += String.fromCharCode(55296 + (c >> 10), 56320 + (c & 1023)); }
            else if (c > 223) s += String.fromCharCode((c & 15) << 12 | (b[i++] & 63) << 6 | b[i++] & 63);
            else if (c > 127) s += String.fromCharCode((c & 31) << 6 | b[i++] & 63);
            else s += String.fromCharCode(c);
        }
        return s;
    }
    function wert(b, a, e) {
        var l = new Leser(b, a, e), v = null, sicht = new DataView(b.buffer, b.byteOffset);
        while (l.i < e) {
            var k = l.v(), f = k >> 3;
            if (f === 1) { var n = l.v(); v = text(b, l.i, l.i + n); l.i += n; }
            else if (f === 2) { v = sicht.getFloat32(l.i, true); l.i += 4; }
            else if (f === 3) { v = sicht.getFloat64(l.i, true); l.i += 8; }
            else if (f === 4 || f === 5) v = l.v();
            else if (f === 6) { v = l.v(); v = v % 2 ? -(v + 1) / 2 : v / 2; }
            else if (f === 7) v = l.v() !== 0;
            else l.ueber(k & 7);
        }
        return v;
    }

    /** Kachel → {ebene: {ausdehnung, teile: [{art 1|2|3, eig, linien: [[x,y,…],…]}]}}, nur Ebenen aus [nur]. */
    R.mvt = function (b, nur) {
        var l = new Leser(b, 0, b.length), aus = {};
        while (l.i < l.e) {
            var k = l.v();
            if (k >> 3 !== 3) { l.ueber(k & 7); continue; }
            var n = l.v(), e = ebene(b, l.i, l.i + n, nur);
            l.i += n;
            if (e) aus[e.name] = e;
        }
        return aus;
    };
    function ebene(b, a, e, nur) {
        var l = new Leser(b, a, e), name = '', keys = [], werte = [], teile = [], ext = 4096, i;
        while (l.i < e) {
            var k = l.v(), f = k >> 3, n;
            if ((k & 7) === 2) {
                n = l.v();
                if (f === 1) { name = text(b, l.i, l.i + n); if (!nur[name]) return null; }
                else if (f === 2) teile.push([l.i, l.i + n]);
                else if (f === 3) keys.push(text(b, l.i, l.i + n));
                else if (f === 4) werte.push([l.i, l.i + n]);
                l.i += n;
            } else if (f === 5) ext = l.v();
            else l.ueber(k & 7);
        }
        if (!nur[name]) return null;
        for (i = 0; i < werte.length; i++) werte[i] = wert(b, werte[i][0], werte[i][1]);
        var aus = [];
        for (i = 0; i < teile.length; i++) aus.push(teil(b, teile[i][0], teile[i][1], keys, werte));
        return { name: name, ausdehnung: ext, teile: aus };
    }
    function teil(b, a, e, keys, werte) {
        var l = new Leser(b, a, e), t = { art: 0, eig: {}, linien: [] };
        while (l.i < e) {
            var k = l.v(), f = k >> 3, n, bis;
            if (f === 3) t.art = l.v();
            else if (f === 2) { n = l.v(); bis = l.i + n; while (l.i < bis) { var ki = l.v(); t.eig[keys[ki]] = werte[l.v()]; } }
            else if (f === 4) {
                n = l.v(); bis = l.i + n;
                var x = 0, y = 0, zug = null;
                while (l.i < bis) {
                    var c = l.v(), op = c & 7, m = c >> 3;
                    if (op === 7) { if (zug) zug.zu = true; continue; }
                    for (var j = 0; j < m; j++) {
                        var dx = l.v(), dy = l.v();
                        x += dx % 2 ? -(dx + 1) / 2 : dx / 2; y += dy % 2 ? -(dy + 1) / 2 : dy / 2;
                        if (op === 1) { zug = []; t.linien.push(zug); }
                        if (zug) zug.push(x, y);
                    }
                }
            } else l.ueber(k & 7);
        }
        return t;
    }

    /** Vorzeichen-Fläche eines Rings [x,y,…] (y nach unten): > 0 außen, < 0 Loch. */
    R.flaeche = function (r) {
        var s = 0, n = r.length;
        for (var i = 0; i < n; i += 2) { var j = (i + 2) % n; s += r[i] * r[j + 1] - r[j] * r[i + 1]; }
        return s / 2;
    };

    /**
     * Fahrbahnbreite in Metern nach Straßenart. Die Kacheln kennen keine Spurzahl: das ist eine schlichte Zeichenbreite,
     * keine Aussage über Spuren. 0 = nicht zeichnen (Wege, Schienen, Fähren, Bahnsteige). Fußgängerzonen werden gezeichnet,
     * sonst klafft mitten in der Stadt eine Lücke; als befahrene Straße zählen sie nicht (siehe netz).
     */
    R.breite = function (kind, art) {
        if (art === 'platform' || art === 'bus_stop' || art === 'corridor') return 0;
        if (kind === 'path' && art === 'pedestrian') return 5;
        switch (kind) {
            case 'highway': return 13;
            case 'major_road': return 11;
            case 'medium_road': return 9;
            case 'minor_road': return 7;
            case 'other': return 4;
        }
        return 0;
    };

    /** Ampeln einer Kachel in Metern [x,z,…]. In den Daten steht je Fahrtrichtung ein Punkt: unter [nah] Metern zusammengefasst. */
    R.ampeln = function (eb, g, nah) {
        var h = [], aus = [];
        if (!eb) return aus;
        eb.teile.forEach(function (t) {
            if (t.art !== 1 || t.eig.t !== 'signal') return;
            t.linien.forEach(function (l) {
                var x = l[0] / eb.ausdehnung * g, z = l[1] / eb.ausdehnung * g, i, dx, dz;
                if (x < 0 || z < 0 || x >= g || z >= g) return;            // Rand gehört der Nachbarkachel
                for (i = 0; i < h.length; i++) {
                    dx = h[i].x / h[i].n - x; dz = h[i].z / h[i].n - z;
                    if (dx * dx + dz * dz < nah * nah) { h[i].x += x; h[i].z += z; h[i].n++; return; }
                }
                h.push({ x: x, z: z, n: 1 });
            });
        });
        h.forEach(function (a) { aus.push(a.x / a.n, a.z / a.n); });
        return aus;
    };

    /** Linksverkehr (Großbritannien/Irland, Malta, Zypern): grob nach Lage, entscheidet nur, auf welcher Seite die Gegenspuren liegen. */
    R.links = function (lat, lng) {
        return (lat > 49.9 && lat < 61 && lng > -11 && lng < 1.9 && !(lat < 51.05 && lng > 1.45))
            || (lat > 35.7 && lat < 36.1 && lng > 14.1 && lng < 14.7) || (lat > 34.5 && lat < 35.8 && lng > 32.2 && lng < 34.7);
    };
    /** Straßenbreite, wenn die Spurzahl eingetragen ist: mindestens die übliche Zeichenbreite. */
    R.spurBreite = function (kind, l) { return Math.max(R.breite(kind), l * 3.1); };
    /** Abstände der Trennlinien von der Mitte (rechts = +), {o, mitte}: mitte = Grenze zum Gegenverkehr. */
    R.trenner = function (l, f, w, links) {
        var aus = [];
        for (var i = 1; i < l; i++) aus.push({ o: (i - l / 2) * w / l, mitte: f > 0 && f < l && i === (links ? f : l - f) });
        return aus;
    };
    /** Abstände der Spurmitten der eigenen Richtung (n von l Spuren), in Fahrtrichtung von links nach rechts. */
    R.spurMitten = function (l, n, w, links) {
        var aus = [], ab = links ? 0 : l - n;
        for (var i = 0; i < n; i++) aus.push((ab + i + 0.5 - l / 2) * w / l);
        return aus;
    };
    /** Linienzug p um o Meter nach rechts versetzt. */
    R.versetzt = function (p, o) {
        var n = p.length / 2, aus = [];
        for (var i = 0; i < n; i++) {
            var a = Math.max(0, i - 1), b = Math.min(n - 1, i + 1), dx = p[2 * b] - p[2 * a], dz = p[2 * b + 1] - p[2 * a + 1], l = Math.sqrt(dx * dx + dz * dz) || 1;
            aus.push(p[2 * i] - dz / l * o, p[2 * i + 1] + dx / l * o);
        }
        return aus;
    };
    function rechteck(z, x, y, ux, uz, l, b) {          // Mitte (x,y), Richtung u, Länge l, Breite b
        var m = z.pos.length / 3, h = l / 2, q = b / 2;
        z.pos.push(x - ux * h + uz * q, 0, y - uz * h - ux * q, x - ux * h - uz * q, 0, y - uz * h + ux * q,
            x + ux * h + uz * q, 0, y + uz * h - ux * q, x + ux * h - uz * q, 0, y + uz * h + ux * q);
        z.idx.push(m, m + 1, m + 2, m + 1, m + 3, m + 2);
    }
    /** Striche entlang p (an/aus in Metern), nur soweit ihre Mitte in der Kachel (0..g) liegt; frei(x,y,ux,uz) = false lässt einen Strich weg. */
    R.striche = function (p, b, an, aus, g, z, frei) {
        var rest = aus / 2;
        for (var i = 0; i + 3 < p.length; i += 2) {
            var dx = p[i + 2] - p[i], dz = p[i + 3] - p[i + 1], l = Math.sqrt(dx * dx + dz * dz), s = rest;
            if (!l) continue;
            for (; s < l; s += an + aus) {
                var e = Math.min(l, s + an), t = (s + e) / 2 / l, x = p[i] + dx * t, y = p[i + 1] + dz * t;
                if (e - s > 0.3 && x >= 0 && y >= 0 && x < g && y < g && (!frei || frei(x, y, dx / l, dz / l))) rechteck(z, x, y, dx / l, dz / l, e - s, b);
            }
            rest = s - l;
        }
    };
    /** Kreuzungsflächen: Funktion frei(x,y,ux,uz), false wo eine andere Straße aus s=[{p,b}] quer (> 25°) darüberläuft. */
    R.kreuzungsfrei = function (s, ich) {
        function kasten(a) { if (!a.k) { a.k = [1e9, 1e9, -1e9, -1e9]; for (var i = 0; i < a.p.length; i += 2) { a.k[0] = Math.min(a.k[0], a.p[i]); a.k[1] = Math.min(a.k[1], a.p[i + 1]); a.k[2] = Math.max(a.k[2], a.p[i]); a.k[3] = Math.max(a.k[3], a.p[i + 1]); } } return a.k; }
        var m = kasten(ich), r = 12, nah = s.filter(function (a) { if (a === ich) return false; var k = kasten(a); return k[0] < m[2] + r && k[2] > m[0] - r && k[1] < m[3] + r && k[3] > m[1] - r; });
        return function (x, y, ux, uz) {
            return nah.every(function (a) {
                var k = a.k, h = a.b / 2;
                if (x < k[0] - h || y < k[1] - h || x > k[2] + h || y > k[3] + h) return true;
                var q = R.naechster(a.p, x, y);
                if (!q || q.d > h) return true;
                var dx = a.p[2 * q.i + 2] - a.p[2 * q.i], dz = a.p[2 * q.i + 3] - a.p[2 * q.i + 1], l = Math.sqrt(dx * dx + dz * dz) || 1;
                return Math.abs(dx / l * uz - dz / l * ux) < 0.42;
            });
        };
    };
    /** Zebrastreifen quer über die Straße (Richtung u, Breite b); art 2 = nur zwei Begrenzungslinien. */
    R.zebra = function (x, y, ux, uz, b, art, z) {
        if (art === 2) { rechteck(z, x - ux * 1.6, y - uz * 1.6, -uz, ux, b, 0.3); rechteck(z, x + ux * 1.6, y + uz * 1.6, -uz, ux, b, 0.3); return; }
        var n = Math.max(2, Math.floor(b / 1.1));
        for (var i = 0; i < n; i++) { var o = (i + 0.5 - n / 2) * 1.1; rechteck(z, x - uz * o, y + ux * o, ux, uz, 3.2, 0.55); }
    };
    /** Abbiegepfeil auf einer Spur: Zeichen l, r, s (auch zusammen); u (wenden) wird nicht gezeichnet. */
    R.pfeil = function (x, y, ux, uz, zeichen, z) {
        function p(vor, re) { z.pos.push(x + ux * vor - uz * re, 0, y + uz * vor + ux * re); }
        function spitze(a, b, c) { var m = z.pos.length / 3; p(a[0], a[1]); p(b[0], b[1]); p(c[0], c[1]); z.idx.push(m, m + 1, m + 2); }
        var g = zeichen.indexOf('s') >= 0, seiten = (zeichen.indexOf('l') >= 0 ? [-1] : []).concat(zeichen.indexOf('r') >= 0 ? [1] : []);
        if (!g && !seiten.length) return;
        var ende = g ? 1.2 : 0.6, m = (ende - 2.6) / 2;
        rechteck(z, x + ux * m, y + uz * m, ux, uz, ende + 2.6, 0.3);
        if (g) spitze([1.2, -0.6], [1.2, 0.6], [2.8, 0]);
        seiten.forEach(function (r) {
            rechteck(z, x + ux * 0.45 - uz * r * 0.45, y + uz * 0.45 + ux * r * 0.45, -uz, ux, 0.9, 0.3);
            spitze([1.05, r * 0.8], [-0.15, r * 0.8], [0.45, r * 1.7]);
        });
    };

    /** Band entlang p=[x,z,…] mit Breite b in {pos, idx} (y = 0); runde Enden, wenn [kappen]. Liefert die Zahl der Indizes. */
    R.band = function (p, b, ziel, kappen) {
        var n = p.length / 2, h = b / 2, i, basis = ziel.pos.length / 3, start = ziel.idx.length;
        if (n < 2) return 0;
        for (i = 0; i < n; i++) {
            var ax = p[2 * i] - p[2 * Math.max(0, i - 1)], az = p[2 * i + 1] - p[2 * Math.max(0, i - 1) + 1];
            var bx = p[2 * Math.min(n - 1, i + 1)] - p[2 * i], bz = p[2 * Math.min(n - 1, i + 1) + 1] - p[2 * i + 1];
            var la = Math.sqrt(ax * ax + az * az) || 0, lb = Math.sqrt(bx * bx + bz * bz) || 0;
            if (!la) { ax = bx; az = bz; la = lb; } if (!lb) { bx = ax; bz = az; lb = la; }
            la = la || 1; lb = lb || 1;
            var nx = -(az / la + bz / lb), nz = ax / la + bx / lb, ln = Math.sqrt(nx * nx + nz * nz);
            if (ln < 0.05) { nx = -az / la; nz = ax / la; ln = 1; }
            nx /= ln; nz /= ln;
            var cos = Math.max(0.5, nx * -az / la + nz * ax / la), w = h / cos;
            ziel.pos.push(p[2 * i] + nx * w, 0, p[2 * i + 1] + nz * w, p[2 * i] - nx * w, 0, p[2 * i + 1] - nz * w);
            if (i) { var q = basis + 2 * i; ziel.idx.push(q - 2, q - 1, q, q - 1, q + 1, q); }
        }
        if (kappen) { kreis(p[0], p[1], h, ziel); kreis(p[2 * n - 2], p[2 * n - 1], h, ziel); }
        return ziel.idx.length - start;
    };
    function kreis(x, z, r, ziel) {
        var m = ziel.pos.length / 3, n = 10;
        ziel.pos.push(x, 0, z);
        for (var i = 0; i < n; i++) ziel.pos.push(x + r * Math.cos(i / n * 6.28319), 0, z + r * Math.sin(i / n * 6.28319));
        for (i = 0; i < n; i++) ziel.idx.push(m, m + 1 + i, m + 1 + (i + 1) % n);
    }

    if (!root.document || !root.document.getElementById('karte')) return;   // Test ohne Seite

    // ==================== Seite ====================

    var q = {};
    (root.location.search || '').replace(/^\?/, '').split('&').forEach(function (t) {
        var i = t.indexOf('=');
        if (i > 0) q[decodeURIComponent(t.slice(0, i))] = decodeURIComponent(t.slice(i + 1));
    });
    var HEX = /^#[0-9A-Fa-f]{6}$/;
    var modell = /^[a-z0-9_-]{1,40}$/.test(q.modell || '') ? q.modell : null;
    var lack = HEX.test(q.farbe || '') ? q.farbe : '#E8E8EC';

    var COMMUNITY = 'https://byd.serveone.at/tiles/europe.pmtiles';          // wie Kartenquelle.COMMUNITY_STIL
    var AMPELN = 'https://byd.serveone.at/tiles/signals.pmtiles';            // gleicher Dienst, gleiche Kachel wie die Straßen
    var SPUREN = 'https://byd.serveone.at/tiles/spuren.pmtiles';             // Spuren, Abbiegepfeile, Zebrastreifen (Zoom 14 und 15)
    var OSM = 'https://tile.openstreetmap.de/{z}/{x}/{y}.png';                 // wie Kartenquelle.OSM_KACHELN
    var EBENEN = { roads: 1, buildings: 1, water: 1, landuse: 1, landcover: 1 };
    var GRUEN = { park: 1, garden: 1, grass: 1, meadow: 1, wood: 1, forest: 1, nature_reserve: 1, national_park: 1, cemetery: 1, golf_course: 1, playground: 1, pitch: 1 };
    var STREIFEN = 0.44;                 // Zeichenbreite der Straßenansicht (Anteil), rechts weich ausgeblendet
    var MAX_KACHELN = 14;
    var FPS = [15, 10, 6];

    var T = null, szene = null, zeichner = null, kamS = null, kamK = null, cv = document.getElementById('karte');
    var fertig = false, pausiert = false, parken = false, stufe = 0;
    var farben = { grund: '#071A2B', schrift: '#EAF6F8', route: '#B5F23D', akzent: '#5FD6E6', hell: false };
    var mat = {}, ursprung = null;       // {mx, my, m}: Mercator-Ursprung und Meter je Einheit
    var quelle = 'keine', karteStand = 'keine', kacheln = {}, laeuft = 0, zBisher = 15, fehlerBis = 0;
    var zoomSchritt = 0, unten = 64, kmh = 0;
    var ziel = null, von = null, seit = 0, dauer = 1, pose = null, letzterKurs = null, strassenName = '';
    var route = null;                    // {id, m: Mercator, p: Meter, s: Strecke, i}
    var auto = null, autoStand = modell ? 'laedt' : 'fehler';

    function melde(t) { if (!fertig || t === 'fehler') { fertig = true; document.title = t; } }
    function zerlege(h) { var n = parseInt(h.slice(1), 16); return [(n >> 16) & 255, (n >> 8) & 255, n & 255]; }
    function mische(a, b, t) {
        var x = zerlege(a), y = zerlege(b);
        return '#' + [0, 1, 2].map(function (i) { return ('0' + Math.round(x[i] + (y[i] - x[i]) * t).toString(16)).slice(-2); }).join('');
    }

    var api = {}; root.fahrt = api;

    function flach(o) { return new T.MeshBasicMaterial({ color: 0xffffff, depthTest: false, depthWrite: false, side: T.DoubleSide, transparent: !!o, opacity: o || 1 }); }

    function starten() {
        T = root.THREE;
        try {
            zeichner = new T.WebGLRenderer({ canvas: cv, antialias: true, alpha: false, powerPreference: 'low-power' });
        } catch (e) { melde('fehler'); return; }
        zeichner.autoClear = false;
        zeichner.outputEncoding = T.LinearEncoding;      // Farben genau wie in der Palette
        szene = new T.Scene();
        szene.fog = new T.Fog(0x000000, 60, 400);
        kamS = new T.PerspectiveCamera(38, 1, 1, 1500); kamS.layers.enable(1);
        kamK = new T.OrthographicCamera(-1, 1, 1, -1, 1, 1000); kamK.layers.enable(2); kamK.up.set(0, 0, -1);
        mat.gruen = flach(); mat.wasser = flach(); mat.kante = flach(); mat.klein = flach(); mat.gross = flach();
        mat.strich = flach(); mat.route = flach(); mat.routeRand = flach();
        mat.haus = new T.MeshBasicMaterial({ vertexColors: true, side: T.DoubleSide });
        einfaerben();
        cv.addEventListener('webglcontextlost', function (e) { e.preventDefault(); pausiert = true; document.title = 'fehler'; }, false);
        root.addEventListener('resize', function () { groesse(); planen(true); });
        groesse();
        marken();
        zeichnen();
        var gut = true, p = zeichner.info.programs || [];
        for (var i = 0; i < p.length; i++) if (p[i].diagnostics && p[i].diagnostics.runnable === false) gut = false;
        melde(gut ? 'bereit' : 'fehler');
        if (wartend) { var w = wartend; wartend = null; api.zustand(w); }
    }

    function groesse() {
        if (!zeichner) return;
        zeichner.setPixelRatio(Math.min(root.devicePixelRatio || 1, 1.5) * (stufe ? 0.75 : 1));
        zeichner.setSize(root.innerWidth, root.innerHeight, false);
    }

    function einfaerben() {
        var g = farben.grund, s = farben.schrift, h = farben.hell;
        document.body.style.background = g;
        document.body.style.setProperty('--g', zerlege(g).join(','));
        document.body.style.setProperty('--u', unten + 'px');
        var k = document.getElementById('kulisse');
        k.style.background = h
            ? 'linear-gradient(to bottom,' + mische(g, s, 0.10) + ' 0%,' + mische(g, '#ffffff', 0.5) + ' 44%,' + mische(g, s, 0.07) + ' 46%,' + g + ' 78%)'
            : 'linear-gradient(to bottom,' + mische(g, '#000000', 0.35) + ' 0%,' + mische(g, s, 0.10) + ' 44%,' + mische(g, '#000000', 0.30) + ' 46%,' + mische(g, '#000000', 0.12) + ' 80%)';
        if (!T) return;
        mat.boden = mische(g, s, h ? 0.05 : 0);
        mat.gruen.color.set(mische(g, h ? '#4db36a' : '#3fae6a', h ? 0.26 : 0.13));
        mat.wasser.color.set(mische(g, h ? '#3a9fd0' : '#2f86c0', h ? 0.34 : 0.24));
        mat.kante.color.set(mische(g, s, h ? 0.20 : 0.33));
        mat.klein.color.set(h ? '#ffffff' : mische(g, s, 0.15));
        mat.gross.color.set(h ? '#ffffff' : mische(g, s, 0.21));
        mat.strich.color.set(mische(g, s, h ? 0.42 : 0.66));
        mat.haus.color.set(mische(g, s, h ? 0.17 : 0.21));
        mat.route.color.set(farben.route);
        mat.routeRand.color.set(h ? '#ffffff' : mische(farben.route, '#000000', 0.62));
        szene.fog.color.set(mat.boden);
        zeichner.setClearColor(new T.Color(mat.boden), 1);
        namenWeg();
    }

    // ---------- Kacheln ----------

    var archiv = null, ampelArchiv = null, spurArchiv = null;
    function holeVektor(k) {
        if (!archiv) archiv = new root.pmtiles.PMTiles(COMMUNITY);
        if (!ampelArchiv) ampelArchiv = new root.pmtiles.PMTiles(AMPELN);
        function daten(r) { return r && r.data ? new Uint8Array(r.data) : null; }
        if (!spurArchiv) spurArchiv = new root.pmtiles.PMTiles(SPUREN);
        // Ampeln und Spuren sind Beiwerk: fehlen sie, bleibt die Straße trotzdem da
        function beiwerk(a) { return stufe < 2 ? a.getZxy(k.z, k.x, k.y).then(daten).then(null, function () { return null; }) : null; }
        return Promise.all([archiv.getZxy(k.z, k.x, k.y).then(daten), beiwerk(ampelArchiv), beiwerk(spurArchiv)]);
    }

    function welt(mx, my) { return [(mx - ursprung.mx) * ursprung.m, (my - ursprung.my) * ursprung.m]; }

    function kachelnSorgen() {
        if (!ursprung || !pose || parken) return;
        if (quelle === 'keine') { karteStand = 'keine'; return; }
        zBisher = quelle === 'osm' ? 16 : R.kachelZoom(kmh, zBisher);
        var mx = ursprung.mx + ziel.x / ursprung.m, my = ursprung.my + ziel.z / ursprung.m;
        var w = R.kacheln(mx, my, zBisher, zBisher === 14 ? 1100 : quelle === 'osm' ? 480 : 620, ursprung.m).slice(0, 12);
        var jetzt = Date.now(), offen = 0, da = 0, k, i;
        for (i = 0; i < w.length; i++) {
            k = w[i].z + '/' + w[i].x + '/' + w[i].y;
            if (kacheln[k]) { kacheln[k].zuletzt = jetzt; if (kacheln[k].fertig) da++; continue; }
            offen++;
            if (laeuft < 2 && jetzt > fehlerBis) laden(k, w[i]);
        }
        if (da) karteStand = 'ok'; else if (jetzt <= fehlerBis) karteStand = 'fehler'; else karteStand = 'laedt';
        // andere Zoomstufe erst wegräumen, wenn die neue da ist; dazu die ältesten über der Grenze
        var alle = Object.keys(kacheln).sort(function (a, b) { return kacheln[a].zuletzt - kacheln[b].zuletzt; });
        for (i = 0; i < alle.length; i++) {
            var c = kacheln[alle[i]];
            if (!c.fertig) continue;
            var fremd = c.zoom !== zBisher;
            c.gruppe.visible = !fremd || offen > 0;
            if (c.zuletzt < jetzt && (fremd ? offen === 0 : alle.length > MAX_KACHELN)) { wegwerfen(alle[i]); alle.splice(i--, 1); }
        }
    }

    function wegwerfen(k) {
        var c = kacheln[k]; delete kacheln[k];
        szene.remove(c.gruppe);
        c.gruppe.traverse(function (n) { if (n.geometry) n.geometry.dispose(); if (n.material && n.material.map && n.material !== mat.ampel) { n.material.map.dispose(); n.material.dispose(); } });
    }

    function laden(schluessel, k) {
        var e = kacheln[schluessel] = { zuletzt: Date.now(), zoom: k.z, fertig: false, gruppe: new T.Group(), strassen: [], x: k.x, y: k.y }, fuer = quelle;
        laeuft++;
        var geht = fuer === 'osm' ? holeBild(k) : holeVektor(k);
        geht.then(function (d) {
            laeuft--;
            if (quelle !== fuer || kacheln[schluessel] !== e) return;
            if (fuer === 'osm') bildNetz(e, d); else { if (d[0]) netz(e, R.mvt(d[0], EBENEN)); if (d[1]) ampelNetz(e, R.mvt(d[1], { signals: 1 }).signals); if (d[2]) spurNetz(e, R.mvt(d[2], { spuren: 1, pfeile: 1, zebra: 1 })); }
            e.fertig = true; kachelNeu = true; szene.add(e.gruppe); lage(e);
            if (karteStand !== 'ok') karteStand = 'ok';
            namenWeg(); planen(true);
            setTimeout(kachelnSorgen, 60);           // eine Kachel je Runde, damit nichts ruckelt
        }, function () {
            laeuft--;
            if (kacheln[schluessel] === e) delete kacheln[schluessel];
            fehlerBis = Date.now() + 20000;          // ruhig bleiben, nicht dauernd ins Netz
            if (!Object.keys(kacheln).length) karteStand = 'fehler';
            setTimeout(kachelnSorgen, 20500);
        });
    }

    function lage(e) {
        var n = Math.pow(2, e.zoom), p = welt(e.x / n, e.y / n);
        e.gruppe.position.set(p[0], 0, p[1]);
        e.gruppe.scale.set(ursprung.m / e.m, 1, ursprung.m / e.m);
    }

    function kachelMeter(e) {
        var n = Math.PI - 2 * Math.PI * (e.y + 0.5) / Math.pow(2, e.zoom);
        e.m = R.meterJeEinheit(180 / Math.PI * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n))));
        return e.m / Math.pow(2, e.zoom);
    }

    function netzTeil(z, material, ordnung, gruppe) {
        if (!z.idx.length) return null;
        var g = new T.BufferGeometry();
        g.setAttribute('position', new T.Float32BufferAttribute(z.pos, 3));
        if (z.ton) g.setAttribute('color', new T.BufferAttribute(new Uint8Array(z.ton), 3, true));
        g.setIndex(z.pos.length / 3 > 65535 ? new T.Uint32BufferAttribute(z.idx, 1) : new T.Uint16BufferAttribute(z.idx, 1));
        var m = new T.Mesh(g, material);
        m.renderOrder = ordnung; gruppe.add(m);
        return m;
    }

    function netz(e, d) {
        var g = kachelMeter(e);
        function zu(r, ext) { var a = new Array(r.length); for (var i = 0; i < r.length; i++) a[i] = r[i] / ext * g; return a; }
        function leer(ton) { return { pos: [], idx: [], ton: ton ? [] : null }; }
        var gruen = leer(), wasser = leer(), kante = leer(), klein = leer(), gross = leer(), haus = leer(true);

        function polygone(eb, ziel, darf, hoehe) {
            if (!eb) return;
            eb.teile.forEach(function (t) {
                if (t.art !== 3 || !darf(t.eig)) return;
                var aussen = null, loecher = [];
                function raus() { if (aussen) fuellen(aussen, loecher, ziel, hoehe ? hoehe(t.eig) : 0); }
                t.linien.forEach(function (r) {
                    var f = R.flaeche(r);
                    if (f > 0) { raus(); aussen = zu(r, eb.ausdehnung); loecher = []; } else if (f < 0 && aussen) loecher.push(zu(r, eb.ausdehnung));
                });
                raus();
            });
        }
        function punkte(r) { var a = []; for (var i = 0; i < r.length; i += 2) a.push(new T.Vector2(r[i], r[i + 1])); return a; }
        function fuellen(a, loecher, ziel, h) {
            var va = punkte(a), vl = loecher.map(punkte), drei;
            try { drei = T.ShapeUtils.triangulateShape(va, vl); } catch (x) { return; }
            var b = ziel.pos.length / 3;
            va.concat.apply(va, vl).forEach(function (v) { ziel.pos.push(v.x, h, v.y); if (ziel.ton) ziel.ton.push(255, 255, 255); });
            drei.forEach(function (f) { ziel.idx.push(b + f[0], b + f[2], b + f[1]); });
            if (!h) return;
            [a].concat(loecher).forEach(function (r) {
                for (var i = 0; i < r.length; i += 2) {
                    var j = (i + 2) % r.length, dx = r[j] - r[i], dz = r[j + 1] - r[i + 1], l = Math.sqrt(dx * dx + dz * dz);
                    if (l < 0.3) continue;
                    var c = Math.round(255 * (0.50 + 0.26 * Math.abs(dx / l))), n = ziel.pos.length / 3;
                    ziel.pos.push(r[i], 0, r[i + 1], r[j], 0, r[j + 1], r[i], h, r[i + 1], r[j], h, r[j + 1]);
                    for (var k = 0; k < 4; k++) ziel.ton.push(c, c, c);
                    ziel.idx.push(n, n + 2, n + 1, n + 1, n + 2, n + 3);
                }
            });
        }
        polygone(d.landcover, gruen, function (p) { return GRUEN[p.kind]; });
        polygone(d.landuse, gruen, function (p) { return GRUEN[p.kind]; });
        polygone(d.water, wasser, function () { return true; });
        // Höhe aus den Daten, zum Fahren gedeckelt, damit kein Block die Straße verdeckt; ohne Angabe ein flacher Block
        if (stufe < 2) polygone(d.buildings, haus, function (p) { return p.kind !== 'address'; }, function (p) { return Math.max(3, Math.min(16, +p.height || 6)); });

        if (d.roads) d.roads.teile.forEach(function (t) {
            if (t.art !== 2) return;
            var b = R.breite(t.eig.kind, t.eig.kind_detail);
            if (!b) return;
            var eig = t.eig, name = eig.name || eig.ref || '';
            t.linien.forEach(function (r) {
                var p = zu(r, d.roads.ausdehnung), dick = b >= 9;
                R.band(p, b + 1.5, kante, true);
                R.band(p, b, dick ? gross : klein, true);
                var k = [1e9, 1e9, -1e9, -1e9];
                for (var i = 0; i < p.length; i += 2) { k[0] = Math.min(k[0], p[i]); k[1] = Math.min(k[1], p[i + 1]); k[2] = Math.max(k[2], p[i]); k[3] = Math.max(k[3], p[i + 1]); }
                if (eig.kind !== 'path') e.strassen.push({ name: name, p: p, k: k, b: b });
            });
        });
        netzTeil(gruen, mat.gruen, 1, e.gruppe); netzTeil(wasser, mat.wasser, 2, e.gruppe); netzTeil(kante, mat.kante, 3, e.gruppe);
        netzTeil(klein, mat.klein, 4, e.gruppe); netzTeil(gross, mat.gross, 5, e.gruppe);
        e.haus = netzTeil(haus, mat.haus, 10, e.gruppe);
    }

    /** Fahrspuren, Abbiegepfeile und Zebrastreifen, nur in der schrägen Ansicht (auf der flachen Karte zu klein). */
    function spurNetz(e, d) {
        var g = kachelMeter(e), n = Math.pow(2, e.zoom), lat = Math.atan(Math.sinh(Math.PI * (1 - 2 * (e.y + 0.5) / n))) * 180 / Math.PI;
        var links = R.links(lat, (e.x + 0.5) / n * 360 - 180), kante = { pos: [], idx: [] }, klein = { pos: [], idx: [] }, gross = { pos: [], idx: [] }, weiss = { pos: [], idx: [] }, breit = [];
        function jede(eb, art, tu) { if (eb) eb.teile.forEach(function (t) { if (t.art === art) t.linien.forEach(function (r) { tu(t.eig, r.map(function (v) { return v / eb.ausdehnung * g; })); }); }); }
        function drin(p) { return p[0] >= 0 && p[1] >= 0 && p[0] < g && p[1] < g; }
        jede(d.spuren, 2, function (o, p) {
            var w = R.spurBreite(o.k, o.l);
            if (w > R.breite(o.k)) { R.band(p, w + 1.5, kante, true); R.band(p, w, o.k === 'minor_road' ? klein : gross, true); }
            breit.push({ p: p, b: w, o: o });
        });
        breit.forEach(function (s) {
            var o = s.o, p = s.p, w = s.b, frei = R.kreuzungsfrei(breit, s);
            R.trenner(o.l, o.f, w, links).forEach(function (t) { R.striche(R.versetzt(p, t.o), t.mitte ? 0.3 : 0.22, t.mitte ? 6 : 3, t.mitte ? 3 : 6, g, weiss, frei); });
        });
        jede(d.pfeile, 1, function (o, p) {
            if (!drin(p)) return;
            var t = o.t.split('|'), r = o.h * Math.PI / 180, ux = Math.sin(r), uz = -Math.cos(r);
            R.spurMitten(o.l, t.length, R.spurBreite(o.k, o.l), links).forEach(function (m, i) { R.pfeil(p[0] - uz * m, p[1] + ux * m, ux, uz, t[i], weiss); });
        });
        jede(d.zebra, 1, function (o, p) {
            if (!drin(p)) return;
            // Richtung und Breite von der Straße, auf der der Übergang liegt; liegt er auf keiner gezeichneten, entfällt er
            var best = null;
            breit.concat(e.strassen).forEach(function (s) { var q = R.naechster(s.p, p[0], p[1]); if (q && q.d < 2.5 && (!best || q.d < best.d - 0.3)) best = { d: q.d, i: q.i, s: s }; });
            if (!best) return;
            var a = best.s.p, dx = a[2 * best.i + 2] - a[2 * best.i], dz = a[2 * best.i + 3] - a[2 * best.i + 1], l = Math.sqrt(dx * dx + dz * dz) || 1;
            R.zebra(p[0], p[1], dx / l, dz / l, best.s.b, o.m, weiss);
        });
        [[kante, mat.kante, 3], [klein, mat.klein, 4], [gross, mat.gross, 5], [weiss, mat.strich, 6]].forEach(function (x) { var m = netzTeil(x[0], x[1], x[2], e.gruppe); if (m) m.layers.set(1); });
    }

    /** Ampeln nur in der schrägen Ansicht; Häuser davor verdecken sie. */
    function ampelNetz(e, eb) {
        var a = R.ampeln(eb, kachelMeter(e), 14), pos = [];
        if (!a.length) return;
        for (var i = 0; i < a.length; i += 2) pos.push(a[i], 4, a[i + 1]);
        var g = new T.BufferGeometry(); g.setAttribute('position', new T.Float32BufferAttribute(pos, 3));
        var m = new T.Points(g, mat.ampel); m.renderOrder = 12; m.layers.set(1); e.gruppe.add(m);
    }

    function holeBild(k) {
        return new Promise(function (ja, nein) {
            var b = new Image(); b.crossOrigin = 'anonymous';
            b.onload = function () { ja(b); }; b.onerror = function () { nein(new Error('bild')); };
            b.src = OSM.replace('{z}', k.z).replace('{x}', k.x).replace('{y}', k.y);
        });
    }
    function bildNetz(e, b) {
        var g = kachelMeter(e), c = document.createElement('canvas'); c.width = c.height = 256;
        var x = c.getContext('2d');
        // Rasterkacheln sind hell; im dunklen Design umgekehrt wie auf der Panoptes-Karte
        if (!farben.hell) x.filter = 'invert(1) hue-rotate(180deg) saturate(.55) brightness(.62)';
        x.drawImage(b, 0, 0, 256, 256);
        var t = new T.CanvasTexture(c); t.anisotropy = 4;
        var m = new T.Mesh(new T.PlaneGeometry(g, g), new T.MeshBasicMaterial({ map: t, depthTest: false, depthWrite: false }));
        m.rotation.x = -Math.PI / 2; m.position.set(g / 2, 0, g / 2); m.renderOrder = 2;
        e.gruppe.add(m);
    }

    function alleWeg() { Object.keys(kacheln).forEach(wegwerfen); namenWeg(); }

    // ---------- Auto, Pfeil, Route, Namen ----------

    var wagen = null, wagenSchatten = null, pfeil = null, routeS = null, routeK = null, namen = null, namenMitte = null;

    function leinwand(b, h, malen) {
        var c = document.createElement('canvas'); c.width = b; c.height = h; malen(c.getContext('2d'), b, h);
        var t = new T.CanvasTexture(c); t.minFilter = T.LinearFilter; t.generateMipmaps = false; return t;
    }

    function marken() {
        // Standort-Pfeil der flachen Karte: eigenes Zeichen (runde Scheibe, Richtungskeil)
        pfeil = new T.Sprite(new T.SpriteMaterial({ map: leinwand(96, 96, function (x) {
            x.fillStyle = 'rgba(0,0,0,.28)'; x.beginPath(); x.arc(48, 50, 42, 0, 7); x.fill();
            x.fillStyle = '#ffffff'; x.beginPath(); x.arc(48, 47, 38, 0, 7); x.fill();
            x.fillStyle = '#0A2238'; x.beginPath(); x.moveTo(48, 20); x.lineTo(67, 66); x.quadraticCurveTo(48, 53, 29, 66); x.closePath(); x.fill();
        }), depthTest: false, depthWrite: false, fog: false }));
        pfeil.renderOrder = 30; pfeil.layers.set(2); szene.add(pfeil);
        // Ampel: eigenes schlichtes Zeichen, alle drei Lichter gleich hell (welche Farbe gerade gilt, weiß die Karte nicht)
        mat.ampel = new T.PointsMaterial({ size: 7, sizeAttenuation: true, transparent: true, alphaTest: 0.2, depthWrite: false, fog: false, map: leinwand(64, 64, function (x) {
            x.fillStyle = 'rgba(255,255,255,.85)'; x.fillRect(19, 3, 26, 58);
            x.fillStyle = '#10202c'; x.fillRect(22, 6, 20, 52);
            ['#ff6b5e', '#ffc84a', '#5fe08a'].forEach(function (f, i) { x.fillStyle = f; x.beginPath(); x.arc(32, 16 + 16 * i, 6.5, 0, 7); x.fill(); });
        }) });
        wagenSchatten = new T.Mesh(new T.PlaneGeometry(5.4, 9.4), new T.MeshBasicMaterial({ transparent: true, depthTest: false, depthWrite: false, map: leinwand(64, 64, function (x) {
            var g = x.createRadialGradient(32, 32, 4, 32, 32, 32); g.addColorStop(0, 'rgba(0,0,0,.6)'); g.addColorStop(1, 'rgba(0,0,0,0)');
            x.fillStyle = g; x.fillRect(0, 0, 64, 64);
        }) }));
        wagenSchatten.rotation.order = 'YXZ'; wagenSchatten.rotation.x = -Math.PI / 2;
        wagenSchatten.renderOrder = 19; wagenSchatten.layers.set(1); szene.add(wagenSchatten);
        // bis das Modell fotografiert ist: schlichter Keil in Akzentfarbe
        wagen = new T.Sprite(new T.SpriteMaterial({ map: leinwand(128, 128, function (x) {
            x.fillStyle = farben.akzent; x.strokeStyle = 'rgba(255,255,255,.9)'; x.lineWidth = 6; x.lineJoin = 'round';
            x.beginPath(); x.moveTo(64, 22); x.lineTo(98, 104); x.lineTo(64, 86); x.lineTo(30, 104); x.closePath(); x.fill(); x.stroke();
        }), depthTest: false, depthWrite: false, fog: false }));
        wagen.center.set(0.5, 0.5); wagen.scale.set(6, 6, 1); wagen.renderOrder = 20; wagen.layers.set(1); szene.add(wagen);
    }

    function routeSetzen(r) {
        if (!r) { route = null; routeZeichnen(); return; }
        if (r.form) route = { id: r.id, m: R.polyline(r.form), i: -1 };
        if (!route || route.id !== r.id) { route = null; routeZeichnen(); return; }
        if (r.form) routeMeter();
        route.status = r.status;
    }
    function routeMeter() {
        var n = route.m.length, p = route.p = new Float64Array(n), s = route.s = new Float64Array(n / 2);
        for (var i = 0; i < n; i += 2) {
            var w = welt(route.m[i], route.m[i + 1]); p[i] = w[0]; p[i + 1] = w[1];
            if (i) { var dx = p[i] - p[i - 2], dz = p[i + 1] - p[i - 1]; s[i / 2] = s[i / 2 - 1] + Math.sqrt(dx * dx + dz * dz); }
        }
        route.i = -1;
    }
    /** Punkt der Route bei Strecke s (Meter ab Start): [x, z]. */
    function beiStrecke(s) {
        var a = route.s, n = a.length, i = Math.max(0, Math.min(n - 2, route.i < 0 ? 0 : route.i));
        while (i > 0 && a[i] > s) i--;
        while (i < n - 2 && a[i + 1] < s) i++;
        var l = a[i + 1] - a[i], t = l > 0 ? Math.max(0, Math.min(1, (s - a[i]) / l)) : 0, p = route.p;
        return [p[2 * i] + t * (p[2 * i + 2] - p[2 * i]), p[2 * i + 1] + t * (p[2 * i + 3] - p[2 * i + 1])];
    }

    var bandAb = 0, bandSchritte = [];
    function routeZeichnen() {
        [routeS, routeK].forEach(function (g) { if (g) { szene.remove(g); g.traverse(function (n) { if (n.geometry) n.geometry.dispose(); }); } });
        routeS = routeK = null; bandSchritte = [];
        if (!route || !route.p || !ziel || route.status === 'abseits' || route.status === 'angekommen') return;
        var ende = route.s[route.s.length - 1], ab = ziel.s !== undefined ? (von && von.s !== undefined ? Math.min(von.s, ziel.s) : ziel.s) : null;
        if (ab === null) return;                         // nicht auf der Route: nichts vorgaukeln
        bandAb = Math.max(0, ab - 4);
        var p = [], s = bandAb, max = Math.min(ende, bandAb + 5000);
        // Nahbereich fein (für das Mitwandern des Anfangs), danach die Stützpunkte der Route
        while (s < Math.min(max, bandAb + 160)) { var w = beiStrecke(s); p.push(w[0], w[1]); bandSchritte.push(s); s += 2; }
        for (var i = 0; i < route.s.length; i++) if (route.s[i] > s && route.s[i] < max) p.push(route.p[2 * i], route.p[2 * i + 1]);
        var e = beiStrecke(max); p.push(e[0], e[1]);
        function gruppe(b, rand, schicht) {
            var g = new T.Group();
            [[b + rand, mat.routeRand, 8], [b, mat.route, 9]].forEach(function (x) {
                var z = { pos: [], idx: [] }; R.band(p, x[0], z, false);
                var m = netzTeil(z, x[1], x[2], g); if (m) { m.layers.set(schicht); m.frustumCulled = false; m.laenge = z.idx.length; }
            });
            szene.add(g); return g;
        }
        routeS = gruppe(2.8, 0.7, 1);
        routeK = gruppe(6 * kartenMpp(), 3 * kartenMpp(), 2);
    }
    function routeAnfang() {
        if (!routeS || pose.s === undefined) return;
        var k = 0; while (k < bandSchritte.length - 1 && bandSchritte[k + 1] < pose.s + 1.5) k++;
        [routeS, routeK].forEach(function (g) { g.children.forEach(function (m) { m.geometry.setDrawRange(k * 6, m.laenge); }); });
    }

    /** Meter je Bildpunkt der flachen Karte. */
    function kartenMpp() {
        var b = kmh > 80 ? 2600 : 950;
        return b * Math.pow(1.5, -zoomSchritt) / (root.innerWidth * (1 - 0.36));
    }

    function namenWeg() { if (namen) { szene.remove(namen); namen.children.forEach(function (m) { m.material.map.dispose(); m.material.dispose(); m.geometry.dispose(); }); } namen = null; }

    /** Straßennamen der flachen Karte: liegen auf der Straße, höchstens neun, nur wo der Name wirklich Platz hat. */
    function namenSetzen() {
        namenWeg(); namen = new T.Group(); namenMitte = [ziel.x, ziel.z];
        var mpp = kartenMpp(), bw = root.innerWidth * 0.34 * mpp, bh = root.innerHeight * 0.24 * mpp, kand = [], benutzt = {}, plaetze = [];
        var mess = document.createElement('canvas').getContext('2d'); mess.font = '600 26px Manrope, sans-serif';
        Object.keys(kacheln).forEach(function (k) {
            var e = kacheln[k]; if (!e.fertig || !e.gruppe.visible) return;
            var f = e.gruppe.scale.x, ox = e.gruppe.position.x, oz = e.gruppe.position.z;
            e.strassen.forEach(function (s) {
                if (!s.name) return;
                for (var i = 0; i + 3 < s.p.length; i += 2) {
                    var ax = s.p[i] * f + ox, az = s.p[i + 1] * f + oz, j = i + 2, dx = 0, dz = 0, r0 = null;
                    for (; j < s.p.length; j += 2) {                       // so weit die Straße annähernd gerade läuft
                        var nx = s.p[j] * f + ox - ax, nz = s.p[j + 1] * f + oz - az, r = Math.atan2(nz, nx);
                        if (r0 === null) r0 = r; else if (Math.abs(R.dreh(r0 * 57.3, r * 57.3)) > 9) break;
                        dx = nx; dz = nz;
                    }
                    var l = Math.sqrt(dx * dx + dz * dz), mx = ax + dx / 2, mz = az + dz / 2;
                    if (Math.abs(mx - ziel.x) < bw && Math.abs(mz - ziel.z) < bh) kand.push({ name: s.name, x: mx, z: mz, w: Math.atan2(dz, dx), l: l, g: l * s.b });
                }
            });
        });
        kand.sort(function (a, b) { return b.g - a.g; });
        for (var i = 0; i < kand.length && namen.children.length < 9; i++) {
            var c = kand[i], tb = mess.measureText(c.name).width / 2 + 8;
            if (benutzt[c.name] || c.l < tb * mpp * 1.05) continue;
            if (Math.abs(c.x - ziel.x) < 40 * mpp && Math.abs(c.z - ziel.z) < 40 * mpp) continue;     // nicht unter dem Pfeil
            var frei = plaetze.every(function (o) { var a = c.x - o.x, b = c.z - o.z; return Math.sqrt(a * a + b * b) > (tb + o.t) * 0.62 * mpp; });
            if (!frei) continue;
            benutzt[c.name] = 1; plaetze.push({ x: c.x, z: c.z, t: tb });
            namen.add(schrift(c, tb * mpp, 20 * mpp));
        }
        szene.add(namen);
    }
    function schrift(c, b, h) {
        var px = Math.ceil(b / h * 40), t = leinwand(px, 40, function (x) {
            x.font = '600 26px Manrope, sans-serif'; x.textAlign = 'center'; x.textBaseline = 'middle'; x.lineJoin = 'round';
            x.lineWidth = 7; x.strokeStyle = farben.hell ? 'rgba(255,255,255,.95)' : mische(farben.grund, farben.schrift, 0.06);
            x.strokeText(c.name, px / 2, 21); x.fillStyle = mische(farben.grund, farben.schrift, farben.hell ? 0.78 : 0.72); x.fillText(c.name, px / 2, 21);
        });
        var m = new T.Mesh(new T.PlaneGeometry(b, h), new T.MeshBasicMaterial({ map: t, transparent: true, depthTest: false, depthWrite: false, fog: false }));
        var w = c.w; while (w > Math.PI / 2 + 0.02) w -= Math.PI; while (w <= -Math.PI / 2 + 0.02) w += Math.PI;
        m.rotation.set(-Math.PI / 2, 0, -w); m.position.set(c.x, 0, c.z); m.renderOrder = 25; m.layers.set(2);
        return m;
    }

    // ---------- Stand vom Launcher ----------

    function neuerUrsprung(m, lat) {
        ursprung = { mx: m[0], my: m[1], m: R.meterJeEinheit(lat) };
        Object.keys(kacheln).forEach(function (k) { if (kacheln[k].fertig) lage(kacheln[k]); });
        if (route) routeMeter();
        ziel = von = pose = null; namenWeg();
    }

    function alleStrassen(x, z) {
        var aus = [];
        Object.keys(kacheln).forEach(function (k) {
            var e = kacheln[k]; if (!e.fertig || e.zoom !== zBisher) return;
            var f = e.gruppe.scale.x, lx = (x - e.gruppe.position.x) / f, lz = (z - e.gruppe.position.z) / f, g = e.m / Math.pow(2, e.zoom);
            if (lx < -30 || lz < -30 || lx > g + 30 || lz > g + 30) return;
            var s = R.strasse(e.strassen, lx, lz, letzterKurs, 16);
            if (s) { s.x = s.x * f + e.gruppe.position.x; s.z = s.z * f + e.gruppe.position.z; aus.push(s); }
        });
        aus.sort(function (a, b) { return a.wert - b.wert; });
        return aus[0] || null;
    }

    function position(p, jetzt) {
        var m = R.merk(p.lat, p.lng);
        if (!ursprung || Math.abs(m[0] - ursprung.mx) * ursprung.m > 8000 || Math.abs(m[1] - ursprung.my) * ursprung.m > 8000) neuerUrsprung(m, p.lat);
        var w = welt(m[0], m[1]), n = { x: w[0], z: w[1] };
        if (typeof p.kurs === 'number') letzterKurs = p.kurs;
        n.kurs = letzterKurs === null ? (ziel ? ziel.kurs : 0) : letzterKurs;
        if (route && route.p && route.status === 'aktiv') {
            var t = route.i < 0 ? null : R.naechster(route.p, n.x, n.z, route.i - 20, route.i + 400);
            if (!t || t.d > 45) t = R.naechster(route.p, n.x, n.z);
            if (t && t.d <= 45) {
                route.i = t.i; n.x = t.x; n.z = t.z;
                n.s = route.s[t.i] + t.t * (route.s[t.i + 1] - route.s[t.i]);
                var a = beiStrecke(Math.max(0, n.s - 5)), b = beiStrecke(n.s + 9);
                if (Math.abs(b[0] - a[0]) + Math.abs(b[1] - a[1]) > 1) n.kurs = R.kurs(b[0] - a[0], b[1] - a[1]);
            }
        }
        var st = alleStrassen(n.x, n.z);
        strassenName = st ? st.name : '';
        if (st && n.s === undefined) {
            n.x = st.x; n.z = st.z;
            if (letzterKurs !== null) n.kurs = Math.abs(R.dreh(letzterKurs, st.richtung)) <= 90 ? st.richtung : (st.richtung + 180) % 360;
            else if (!ziel) n.kurs = st.richtung;
        }
        var bewegt = !ziel || Math.abs(n.x - ziel.x) + Math.abs(n.z - ziel.z) > 0.6 || Math.abs(R.dreh(ziel.kurs, n.kurs)) > 1.5;
        var sprung = !pose || Math.abs(n.x - pose.x) + Math.abs(n.z - pose.z) > 250;
        if (bewegt) {
            von = sprung ? n : pose; ziel = n;
            dauer = sprung ? 0 : Math.max(300, Math.min(2500, jetzt - letztePos || 1000)); seit = jetzt;
        }
        letztePos = jetzt;
        if (!pose) pose = { x: n.x, z: n.z, kurs: n.kurs, s: n.s };
        return bewegt;
    }
    var letztePos = 0, wartend = null, letzteP = null, kachelNeu = false;

    api.zustand = function (z) {
        if (!z || typeof z !== 'object') return;
        if (!szene) { wartend = z; return; }
        var neu = false, jetzt = Date.now();
        if (z.farben) {
            var alt = JSON.stringify(farben) + unten;
            ['grund', 'schrift', 'route', 'akzent'].forEach(function (k) { if (HEX.test(z.farben[k] || '')) farben[k] = z.farben[k]; });
            farben.hell = z.farben.hell === true;
            if (typeof z.unten === 'number') unten = Math.max(0, Math.min(200, z.unten));
            if (JSON.stringify(farben) + unten !== alt) { if (quelle === 'osm') alleWeg(); einfaerben(); neu = true; }
        }
        if (typeof z.kmh === 'number') kmh = z.kmh;
        var pk = z.ansicht === 'parken';
        if (pk !== parken) { parken = pk; document.body.className = pk ? 'parken' : ''; if (auto) auto.neu(); neu = true; }
        if (z.karte && z.karte !== quelle) { quelle = z.karte; alleWeg(); fehlerBis = 0; neu = true; }
        if (z.route !== undefined) { var rid = route && route.id; if (z.route && z.route.form && !ursprung && z.pos) neuerUrsprung(R.merk(z.pos.lat, z.pos.lng), z.pos.lat); if (ursprung) { routeSetzen(z.route); if ((route && route.id) !== rid) neu = true; } }
        if (z.pos) { letzteP = z.pos; kachelNeu = false; if (position(z.pos, jetzt)) neu = true; }
        if (neu && ziel) routeZeichnen();
        kachelnSorgen();
        if (neu) planen(true);
    };

    api.zoom = function (d) { zoomSchritt = Math.max(-2, Math.min(3, zoomSchritt + (d > 0 ? 1 : -1))); namenWeg(); if (ziel) routeZeichnen(); planen(true); return zoomSchritt; };
    api.pause = function (an) { pausiert = !!an; if (auto) auto.pause(pausiert); if (!pausiert) { letztes = 0; planen(true); } };
    /** Was der Launcher anzeigt: Straßenname aus den Kacheln, Stand der Karte, Stand des Autos, Leistungsstufe. */
    api.lese = function () {
        // Im Stand kommt keine neue Position: sind seither Kacheln dazugekommen, Straße und Namen einmal nachtragen
        if (kachelNeu && letzteP && ursprung) { kachelNeu = false; if (position(letzteP, Date.now())) { routeZeichnen(); planen(true); } }
        return JSON.stringify({ strasse: strassenName, karte: karteStand, auto: autoStand, stufe: stufe, bilder: bilder });
    };

    // ---------- Bild ----------

    var geplant = false, letztes = 0, spaet = 0, bilder = 0, nachholen = false;

    function inBewegung() { return ziel && von && Date.now() - seit < dauer + 40; }
    function planen(sofort) {
        if (sofort) nachholen = true;
        if (geplant || pausiert || parken || document.hidden || !zeichner || !(nachholen || inBewegung())) return;
        geplant = true;
        var warten = Math.max(0, 1000 / FPS[stufe] - (Date.now() - letztes)), soll = Date.now() + warten;
        setTimeout(function () { root.requestAnimationFrame(function () {
            geplant = false; nachholen = false;
            if (pausiert || parken) return;
            messen(Date.now() - soll);
            letztes = Date.now();
            zeichnen();
            planen();
        }); }, warten);
    }
    /** Kommt das Bild dauernd zu spät, ist das Gerät überfordert: sparsamer werden, zuletzt aufgeben. */
    function messen(ms) {
        spaet = spaet * 0.92 + Math.max(0, Math.min(2000, ms)) * 0.08;
        if (++bilder % 30) return;
        var n = R.stufe(stufe, spaet);
        if (n === stufe) return;
        spaet = 0;
        if (n > 2) { pausiert = true; document.title = 'fehler'; return; }
        stufe = n; groesse();
    }

    function posenSchritt() {
        if (!ziel) return;
        var t = dauer ? Math.min(1, (Date.now() - seit) / dauer) : 1;
        if (von && ziel.s !== undefined && von.s !== undefined && route && route.p) {
            pose.s = von.s + (ziel.s - von.s) * t;
            var a = beiStrecke(pose.s); pose.x = a[0]; pose.z = a[1];
        } else if (von) { pose.x = von.x + (ziel.x - von.x) * t; pose.z = von.z + (ziel.z - von.z) * t; pose.s = ziel.s; }
        pose.kurs = von ? von.kurs + R.dreh(von.kurs, ziel.kurs) * t : ziel.kurs;
        // von und pose sind anfangs dasselbe Objekt: für die nächste Runde trennen
        if (von === pose) von = { x: pose.x, z: pose.z, kurs: pose.kurs, s: pose.s };
    }

    function zeichnen() {
        var b = root.innerWidth, h = root.innerHeight;
        zeichner.setScissorTest(false); zeichner.clear();
        if (!ziel) { wagen.visible = pfeil.visible = wagenSchatten.visible = false; return; }
        if (von === pose) von = { x: pose.x, z: pose.z, kurs: pose.kurs, s: pose.s };
        posenSchritt(); routeAnfang();
        if (!namen || !namenMitte || Math.abs(namenMitte[0] - ziel.x) + Math.abs(namenMitte[1] - ziel.z) > 160 * kartenMpp()) namenSetzen();
        wagen.visible = pfeil.visible = wagenSchatten.visible = true;
        var r = pose.kurs * Math.PI / 180, vx = Math.sin(r), vz = -Math.cos(r);
        wagen.position.set(pose.x, 0, pose.z); wagenSchatten.position.set(pose.x, 0, pose.z); wagenSchatten.rotation.y = -r;
        pfeil.position.set(pose.x, 0, pose.z); pfeil.material.rotation = -r;
        var mpp = kartenMpp(); pfeil.scale.set(40 * mpp, 40 * mpp, 1);
        zeichner.setScissorTest(true);

        // Straße: Kamera hinter und über dem Auto
        var sb = Math.round(b * STREIFEN), f = Math.pow(1.35, -zoomSchritt) * (1 + Math.min(130, kmh) / 320);
        kamS.aspect = sb / h; kamS.updateProjectionMatrix();
        // Auto sitzt in der Mitte des sichtbaren Streifens (36 %), nicht in der Mitte des Ausschnitts
        var seite = 4.2 * f;
        kamS.position.set(pose.x - vx * 34 * f - vz * seite, 34 * f, pose.z - vz * 34 * f + vx * seite);
        kamS.lookAt(pose.x + vx * 19 * f - vz * seite, 0, pose.z + vz * 19 * f + vx * seite);
        szene.fog.near = 80 * f; szene.fog.far = 420 * f;
        hoehe(1);
        zeichner.setViewport(0, 0, sb, h); zeichner.setScissor(0, 0, sb, h);
        zeichner.render(szene, kamS);

        // Flache Karte: Norden oben, Auto etwas rechts der Mitte (links steht die Ankunft)
        var kx = Math.round(b * 0.36), kb = b - kx, kh = Math.round(h * 0.56);
        kamK.left = -kb / 2 * mpp; kamK.right = kb / 2 * mpp; kamK.top = kh / 2 * mpp; kamK.bottom = -kh / 2 * mpp;
        kamK.updateProjectionMatrix();
        var mx = pose.x - kb * 0.10 * mpp, mz = pose.z - (unten / 2 - kh * 0.06) * mpp * -1;
        kamK.position.set(mx, 500, mz); kamK.lookAt(mx, 0, mz);
        szene.fog.near = 1e6; szene.fog.far = 1e7;
        hoehe(0.001);
        zeichner.setViewport(kx, 0, kb, kh); zeichner.setScissor(kx, 0, kb, kh);
        zeichner.clearDepth(); zeichner.render(szene, kamK);
    }
    function hoehe(v) { Object.keys(kacheln).forEach(function (k) { var g = kacheln[k].haus; if (g) g.scale.y = v; }); }

    // ==================== 3D-Auto (rechts bzw. groß beim Parken) ====================

    function autoBauen() {
        var c = document.getElementById('auto'), karte = new root.SurfMateEvCard3D(c, { view: 'three-quarter' });
        var teller = null, winkel = Math.PI + 0.72, tempo = 0, ziehen = false, x0 = 0, still = false, wartet = false, letzt = 0, passt = null, hoeheA = 0.7;
        karte._autoFit = function () {
            var a = karte.carModel, W = root.THREE;
            if (!a || !karte.camera) return;
            if (!teller) {
                karte.camera.fov = 17; karte.renderer.toneMappingExposure = 0.82;
                teller = new W.Group(); karte.scene.add(teller);
                var l = document.createElement('canvas'); l.width = l.height = 128;
                var x = l.getContext('2d'), g = x.createRadialGradient(64, 64, 8, 64, 64, 64);
                g.addColorStop(0, 'rgba(0,0,0,.75)'); g.addColorStop(.55, 'rgba(0,0,0,.42)'); g.addColorStop(1, 'rgba(0,0,0,0)');
                x.fillStyle = g; x.fillRect(0, 0, 128, 128);
                var s = new W.Mesh(new W.PlaneGeometry(1.45, 2.7), new W.MeshBasicMaterial({ map: new W.CanvasTexture(l), transparent: true, depthWrite: false }));
                s.rotation.x = -Math.PI / 2; s.position.y = -0.002; teller.add(s);
                var o = new W.DirectionalLight(0xffffff, 0.7); o.position.set(-2, 5, 5); karte.scene.add(o);
            }
            if (passt !== a) {
                if (a.parent) a.parent.remove(a);
                a.rotation.set(0, 0, 0); a.scale.set(1, 1, 1); a.position.set(0, 0, 0); a.updateMatrixWorld(true);
                var box = new W.Box3().setFromObject(a), gr = box.getSize(new W.Vector3()), m = box.getCenter(new W.Vector3()), k = 2 / Math.max(gr.x, gr.z, 1e-6);
                a.scale.set(k, k, k); a.position.set(-m.x * k, -box.min.y * k, -m.z * k); hoeheA = gr.y * k;
                passt = a;
            }
            if (a.parent !== teller) teller.add(a);
            teller.rotation.y = winkel;
            var cam = karte.camera, w = c.clientWidth || 300, h = c.clientHeight || 150, tan = Math.tan(cam.fov * Math.PI / 360);
            cam.aspect = w / h;
            var d = Math.max(hoeheA * 0.86 / tan, 1.18 / (tan * cam.aspect));
            cam.position.set(0, d * 0.20 + hoeheA * 0.4, d); cam.lookAt(0, hoeheA * 0.44, 0); cam.updateProjectionMatrix();
        };
        function malen() { if (teller) teller.rotation.y = winkel; karte._renderOnce(); }
        function weiter() {
            if (wartet || still || Math.abs(tempo) < 0.0015) return;
            wartet = true;
            setTimeout(function () { root.requestAnimationFrame(function () { wartet = false; if (still || ziehen) return; winkel += tempo; tempo *= 0.86; malen(); weiter(); }); }, Math.max(0, 40 - (Date.now() - letzt)));
            letzt = Date.now();
        }
        // Nur der Finger dreht das Auto; von selbst dreht es sich in dieser Vorlage nie.
        c.addEventListener('pointerdown', function (e) { ziehen = true; x0 = e.clientX; tempo = 0; try { c.setPointerCapture(e.pointerId); } catch (x) {} });
        c.addEventListener('pointermove', function (e) { if (!ziehen) return; tempo = (e.clientX - x0) / (c.clientWidth || 600) * Math.PI * 1.5; x0 = e.clientX; winkel += tempo; malen(); });
        function los() { if (ziehen) { ziehen = false; weiter(); } }
        c.addEventListener('pointerup', los); c.addEventListener('pointercancel', los);
        c.addEventListener('webglcontextlost', function () { autoStand = 'fehler'; }, false);

        /** Einmal von hinten oben fotografieren: das Bild steht auf der Straße (kein zweites Modell im Speicher). */
        function vonHinten() {
            var cam = karte.camera, b = c.width, h = c.height, altA = cam.aspect;
            teller.rotation.y = 0;
            var a = 0.62, d = 2.9 / (Math.tan(cam.fov * Math.PI / 360) * 2);
            cam.aspect = b / h; cam.position.set(0, hoeheA * 0.4 + Math.sin(a) * d * 1.05, Math.cos(a) * d * 1.05); cam.lookAt(0, hoeheA * 0.4, 0); cam.updateProjectionMatrix();
            teller.children[0].visible = false;
            karte.renderer.render(karte.scene, cam);
            var l = document.createElement('canvas'), g = Math.min(b, h); l.width = l.height = 256;
            l.getContext('2d').drawImage(c, (b - g) / 2, (h - g) / 2, g, g, 0, 0, 256, 256);
            teller.children[0].visible = true; cam.aspect = altA; karte._autoFit(); malen();
            if (!wagen) return;
            wagen.material.map.dispose(); wagen.material.map = new T.CanvasTexture(l); wagen.material.needsUpdate = true;
            wagen.scale.set(9.4, 9.4, 1); wagen.center.set(0.5, 0.46);
            planen(true);
        }
        karte.onceAfterRender(function () {
            var gut = true, p = (karte.renderer.info && karte.renderer.info.programs) || [];
            for (var i = 0; i < p.length; i++) if (p[i].diagnostics && p[i].diagnostics.runnable === false) gut = false;
            if (!gut) { autoStand = 'fehler'; c.style.visibility = 'hidden'; return; }
            karte._autoFit(); malen(); autoStand = 'bereit';
            try { vonHinten(); } catch (e) { /* der Keil bleibt stehen */ }
        });
        setTimeout(function () { if (autoStand === 'laedt') autoStand = 'fehler'; }, 20000);
        karte.setColor(lack); karte.setModel(modell);
        return { pause: function (an) { still = an; if (!an) malen(); }, neu: function () { setTimeout(function () { karte._handleResize(); malen(); }, 30); }, weg: function () { karte.dispose(); } };
    }

    // ---------- Start ----------

    if (!root.WebGLRenderingContext || typeof root.SurfMateEvCard3D !== 'function' || (navigator.deviceMemory && navigator.deviceMemory < 1)) { melde('fehler'); return; }
    if (modell) auto = autoBauen();
    // three.js lädt ev-card-3d.js; ohne Modell gibt es trotzdem eine Karte
    var versuche = 0;
    (function warten() {
        if (root.THREE && root.THREE.WebGLRenderer) { try { starten(); } catch (e) { melde('fehler'); } return; }
        if (++versuche === 1 && !modell) { var s = document.createElement('script'); s.src = '../shared/vendor/three.min.js'; document.head.appendChild(s); }
        if (versuche > 200) { melde('fehler'); return; }
        setTimeout(warten, 100);
    })();
    document.addEventListener('visibilitychange', function () { if (!document.hidden) planen(true); });
    root.addEventListener('pagehide', function () { pausiert = true; try { if (auto) auto.weg(); zeichner.dispose(); zeichner.forceContextLoss(); } catch (e) {} });
}(typeof window !== 'undefined' ? window : this));
