/**
 * Panoptes — Tacho-Designs (0.1.37). Ein Renderer für das Fahrerdisplay
 * (local/tacho-ansicht.html in der TachoAnsichtActivity) und die Vorschau in der
 * Web-Oberfläche (vehicle-control.html). Eigene Grafik, nur Canvas 2D, kein Netz.
 *
 *   var t = PanoptesTacho.create(canvas, { design: 'klar' });
 *   t.setze({ kmh, kw, soc, reichweiteKm, gang, aussenC, kmStand, design,
 *             navi: { typ, distanzM, restM, restS, richtung, skizze:[x,y,x,y,…] } });
 *   t.design('sport');  t.stop();
 *   PanoptesTacho.demo(sekunden) → Beispieldaten (Vorschau, Browser-Test)
 *   PanoptesTacho.DESIGNS → ['klar','sport','nacht','horizont','route']
 *   0.1.41: Design 'eigen' mit d.eigen (Farben, Schrift, Zeigerform, feste Plätze), t.eigen(obj) für die
 *   Live-Vorschau, PanoptesTacho.pruefeEigen/vorlage/kontrast (Regeln wie TachoEigen.java).
 *
 * Werte gleiten pro Bild zum Ziel (Daten kommen alle 250 ms, 0.1.38). Es wird nur
 * gezeichnet, solange sich etwas bewegt (höchstens ~30 Bilder/s); sonst einmal pro Minute für die Uhr.
 * Kein Blinken, kein Pulsieren: das Fahrerdisplay soll ruhig bleiben.
 * Skizze = Route voraus in Metern {x rechts, y voraus}, relativ zum Auto.
 * ES5 (WebView 74 am Auto).
 */
(function () {
    'use strict';

    var DESIGNS = ['klar', 'sport', 'nacht', 'horizont', 'route'];
    var EIGEN = 'eigen';   // 0.1.41 „Tacho gestalten“, Daten in d.eigen (geprüft wie TachoEigen.java)
    // 0.1.43.28 (Punkt 3) „3 Abschnitte“: wird zu einem Design der Version 2 (wie TachoAbschnitte.java)
    var ABSCHNITTE = 'abschnitte';
    var TAU = Math.PI * 2;
    var COND = "'Roboto Condensed','sans-serif-condensed','Arial Narrow','Helvetica Neue',sans-serif";
    var SANS = "'Roboto','sans-serif',Arial,sans-serif";

    // Farben je Design. ring = Grundton, ring2 = Verlauf zum Ende, reku = Rekuperation.
    var THEMEN = {
        klar: {
            bg0: '#0E1620', bg1: '#05090D', fg: '#EEF4F8', dim: '#7D8D9C', leise: '#2A3846',
            spur: '#18232E', ring: '#B5F23D', ring2: '#7FE3C4', reku: '#3DD6C6', warn: '#FFB547',
            glanz: 0.35, ziffer: '600', kursiv: false, stil: 'glatt'
        },
        sport: {
            bg0: '#17110F', bg1: '#060505', fg: '#FFFFFF', dim: '#9C8F8A', leise: '#3A2A26',
            spur: '#241A17', ring: '#FF3B1F', ring2: '#FFB020', reku: '#33E0A1', warn: '#FFB020',
            glanz: 0.5, ziffer: '700', kursiv: true, stil: 'segment'
        },
        nacht: {
            bg0: '#000000', bg1: '#000000', fg: '#A6A29C', dim: '#5E5A55', leise: '#24211E',
            spur: '#141210', ring: '#C4581F', ring2: '#C4581F', reku: '#4E8F86', warn: '#C4581F',
            glanz: 0, ziffer: '500', kursiv: false, stil: 'fein'
        },
        horizont: {
            bg0: '#0B2230', bg1: '#03070C', fg: '#F2F7FF', dim: '#8AA3B8', leise: '#24394A',
            spur: '#132634', ring: '#4FD1FF', ring2: '#A57CFF', reku: '#5CF2B5', warn: '#FFC069',
            glanz: 0.45, ziffer: '300', kursiv: false, stil: 'horizont'
        },
        route: {
            bg0: '#0A1218', bg1: '#030507', fg: '#EAF1F6', dim: '#7A8B98', leise: '#22313C',
            spur: '#16212A', ring: '#B5F23D', ring2: '#4FD1FF', reku: '#3DD6C6', warn: '#FFB547',
            glanz: 0.3, ziffer: '600', kursiv: false, stil: 'glatt'
        }
    };

    function clamp(v, a, b) { return v < a ? a : v > b ? b : v; }
    function zahl(v) { return typeof v === 'number' && isFinite(v); }
    function tausender(n) {
        var s = String(Math.round(n));
        return s.replace(/\B(?=(\d{3})+(?!\d))/g, ' ');
    }
    function design(d) { return DESIGNS.indexOf(d) >= 0 || d === EIGEN || d === ABSCHNITTE ? d : 'klar'; }

    // 0.1.42 (T2 Tacho-Galerie): weitere Designs melden sich aus tacho-galerie.js an (eigene Datei, eigene Zeichnung).
    // Filter der Galerie: analog, digital, navi, ruhig.
    var ARTEN_LISTE = ['analog', 'digital', 'navi', 'ruhig'];
    var ARTEN = { klar: ['analog'], sport: ['analog'], nacht: ['analog', 'ruhig'], horizont: ['digital'], route: ['navi'] };
    var EXTRA = {};

    /** def = { thema, arten, zeichne(c, w, h, u, th, d, st, jetzt, H), zeiger?, schrift?, plaetze? } */
    function registriere(name, def) {
        if (!/^[a-z]{3,16}$/.test(name) || DESIGNS.indexOf(name) >= 0 || name === EIGEN) return false;
        if (!def || !def.thema || typeof def.zeichne !== 'function') return false;
        THEMEN[name] = def.thema;
        EXTRA[name] = def;
        ARTEN[name] = (def.arten || []).filter(function (a) { return ARTEN_LISTE.indexOf(a) >= 0; });
        DESIGNS.push(name);
        if (window.PanoptesTacho) window.PanoptesTacho.DESIGNS.push(name);
        return true;
    }

    // ------------------------------------------------------------ Manöver

    /** Valhalla-Typ → {art, winkel}. winkel in Grad, rechts positiv. */
    function manoeverArt(typ) {
        switch (typ) {
            case 4: case 5: case 6: return { art: 'ziel', winkel: 0 };
            case 9: case 23: return { art: 'abbiegen', winkel: 40 };
            case 16: case 24: return { art: 'abbiegen', winkel: -40 };
            case 10: case 18: case 20: case 2: return { art: 'abbiegen', winkel: 90 };
            case 15: case 19: case 21: case 3: return { art: 'abbiegen', winkel: -90 };
            case 11: return { art: 'abbiegen', winkel: 135 };
            case 14: return { art: 'abbiegen', winkel: -135 };
            case 12: return { art: 'wende', winkel: 1 };
            case 13: return { art: 'wende', winkel: -1 };
            case 26: case 27: return { art: 'kreisel', winkel: 0 };
            default: return { art: 'abbiegen', winkel: 0 };
        }
    }

    function entfernung(m) {
        if (!zahl(m)) return '';
        if (m >= 10000) return Math.round(m / 1000) + ' km';
        if (m >= 1000) return (Math.round(m / 100) / 10).toFixed(1).replace('.', ',') + ' km';
        if (m >= 100) return Math.round(m / 50) * 50 + ' m';
        return Math.max(0, Math.round(m / 10) * 10) + ' m';
    }

    function dauer(s) {
        if (!zahl(s)) return '';
        var min = Math.round(s / 60);
        if (min < 60) return min + ' min';
        return Math.floor(min / 60) + ' h ' + ('0' + (min % 60)).slice(-2);
    }

    /** Eigener Abbiegepfeil, mittig bei (x,y), Größe g. */
    function pfeil(c, x, y, g, typ, farbe, grund) {
        var m = manoeverArt(typ);
        c.save();
        c.translate(x, y);
        c.lineCap = 'round';
        c.lineJoin = 'round';
        c.strokeStyle = farbe;
        c.fillStyle = farbe;
        var b = g * 0.16;
        c.lineWidth = b;
        if (m.art === 'ziel') {
            c.beginPath();
            c.arc(0, -g * 0.12, g * 0.26, 0, TAU);
            c.stroke();
            c.beginPath();
            c.arc(0, -g * 0.12, g * 0.09, 0, TAU);
            c.fill();
            c.beginPath();
            c.moveTo(0, g * 0.14);
            c.lineTo(0, g * 0.45);
            c.stroke();
            c.restore();
            return;
        }
        if (m.art === 'kreisel') {
            c.globalAlpha = 0.45;
            c.beginPath();
            c.arc(0, -g * 0.02, g * 0.22, 0, TAU);
            c.stroke();
            c.globalAlpha = 1;
            c.beginPath();
            c.moveTo(0, g * 0.45);
            c.lineTo(0, g * 0.2);
            c.arc(0, -g * 0.02, g * 0.22, Math.PI / 2, -Math.PI * 0.05, true);
            c.stroke();
            spitze(c, g * 0.22 * Math.cos(-Math.PI * 0.05), -g * 0.02 + g * 0.22 * Math.sin(-Math.PI * 0.05),
                -Math.PI * 0.05 - Math.PI / 2 + Math.PI, g);
            c.restore();
            return;
        }
        if (m.art === 'wende') {
            var s = m.winkel;
            c.beginPath();
            c.moveTo(-s * g * 0.16, g * 0.45);
            c.lineTo(-s * g * 0.16, -g * 0.08);
            c.arc(0, -g * 0.08, g * 0.16, Math.PI, 0, s < 0);
            c.lineTo(s * g * 0.16, g * 0.12);
            c.stroke();
            spitze(c, s * g * 0.16, g * 0.2, Math.PI / 2, g);
            c.restore();
            return;
        }
        // Abbiegen: Stamm von unten zur Mitte, dann Ast im Winkel.
        var w = m.winkel * Math.PI / 180;
        var kx = 0, ky = 0;
        var len = g * (Math.abs(m.winkel) > 100 ? 0.3 : 0.38);
        var ex = kx + Math.sin(w) * len, ey = ky - Math.cos(w) * len;
        if (grund) {
            // Weggelassene Geradeaus-Spur andeuten.
            c.globalAlpha = 0.22;
            c.beginPath();
            c.moveTo(0, g * 0.45);
            c.lineTo(0, -g * 0.42);
            c.stroke();
            c.globalAlpha = 1;
        }
        c.beginPath();
        c.moveTo(0, g * 0.45);
        c.lineTo(kx, ky);
        c.lineTo(ex, ey);
        c.stroke();
        spitze(c, ex, ey, w - Math.PI / 2, g);
        c.restore();
    }

    function spitze(c, x, y, richtung, g) {
        var a = g * 0.2;
        c.save();
        c.translate(x, y);
        c.rotate(richtung);
        c.lineWidth = 1;
        c.beginPath();
        c.moveTo(a * 0.75, 0);
        c.lineTo(-a * 0.35, -a * 0.62);
        c.lineTo(-a * 0.35, a * 0.62);
        c.closePath();
        c.fill();
        c.restore();
    }

    // ------------------------------------------------------------ Bausteine

    function text(c, s, x, y, px, farbe, opt) {
        opt = opt || {};
        var sport = opt.familie === SPORT;
        c.font = (opt.kursiv || sport ? 'italic ' : '') + (sport ? '800' : opt.gewicht || '500') + ' ' + Math.max(1, Math.round(px)) + 'px ' + (opt.familie || COND);
        c.fillStyle = farbe;
        c.textAlign = opt.ausrichtung || 'center';
        c.textBaseline = opt.basis || 'middle';
        c.fillText(s, x, y);
    }

    function hintergrund(c, w, h, th, dsg) {
        var g = c.createRadialGradient(w / 2, h * 0.55, h * 0.1, w / 2, h * 0.55, w * 0.62);
        g.addColorStop(0, th.bg0);
        g.addColorStop(1, th.bg1);
        c.fillStyle = g;
        c.fillRect(0, 0, w, h);
        if (dsg === 'sport') {
            // Feine Diagonalschraffur (Karbon-Anmutung), sehr leise.
            c.save();
            c.globalAlpha = 0.07;
            c.strokeStyle = '#FFFFFF';
            c.lineWidth = 1;
            var step = Math.max(4, Math.round(h / 90));
            c.beginPath();
            for (var x = -h; x < w; x += step) { c.moveTo(x, h); c.lineTo(x + h, 0); }
            c.stroke();
            c.restore();
        }
        if (dsg === 'horizont') {
            // Horizontlinie mit weichem Schein.
            var hy = h * 0.66;
            var lg = c.createLinearGradient(0, 0, w, 0);
            lg.addColorStop(0, 'rgba(79,209,255,0)');
            lg.addColorStop(0.3, 'rgba(79,209,255,0.55)');
            lg.addColorStop(0.7, 'rgba(165,124,255,0.55)');
            lg.addColorStop(1, 'rgba(165,124,255,0)');
            c.fillStyle = lg;
            c.fillRect(0, hy, w, Math.max(1, h * 0.004));
            var sg = c.createLinearGradient(0, hy - h * 0.25, 0, hy);
            sg.addColorStop(0, 'rgba(79,209,255,0)');
            sg.addColorStop(1, 'rgba(79,209,255,0.08)');
            c.fillStyle = sg;
            c.fillRect(0, hy - h * 0.25, w, h * 0.25);
        }
    }

    /**
     * Ring-Instrument. von/bis in Bogenmaß (Uhrzeigersinn), anteil 0..1 ab nullAnteil
     * (negativ = in Gegenrichtung, z. B. Rekuperation).
     */
    function ring(c, x, y, r, th, anteil, nullAnteil, opt) {
        opt = opt || {};
        var von = Math.PI * 0.75, bis = Math.PI * 2.25, spanne = bis - von;
        var bw = r * (th.stil === 'fein' ? 0.05 : th.stil === 'segment' ? 0.13 : 0.1);
        c.save();
        c.lineCap = th.stil === 'segment' ? 'butt' : 'round';
        // Spur
        c.strokeStyle = th.spur;
        c.lineWidth = bw;
        c.beginPath();
        c.arc(x, y, r, von, bis);
        c.stroke();
        // Skala
        var striche = opt.striche || 10;
        c.strokeStyle = th.leise;
        c.lineWidth = Math.max(1, r * 0.012);
        for (var i = 0; i <= striche; i++) {
            var a = von + spanne * i / striche;
            var r1 = r - bw * 0.9, r2 = r - bw * (i % 2 === 0 ? 1.9 : 1.4);
            c.beginPath();
            c.moveTo(x + Math.cos(a) * r1, y + Math.sin(a) * r1);
            c.lineTo(x + Math.cos(a) * r2, y + Math.sin(a) * r2);
            c.stroke();
        }
        // Wert
        var a0 = von + spanne * nullAnteil;
        var a1 = von + spanne * clamp(nullAnteil + anteil, 0, 1);
        var farbe = opt.reku ? th.reku : th.ring;
        if (Math.abs(a1 - a0) > 0.002) {
            var anf = Math.min(a0, a1), ende = Math.max(a0, a1);
            if (th.stil === 'segment') {
                var seg = 36, lueck = spanne / seg;
                for (var s = 0; s < seg; s++) {
                    var sa = von + lueck * s, sb = sa + lueck * 0.72;
                    if (sb < anf - 0.001 || sa > ende + 0.001) continue;
                    var f = s / seg;
                    c.strokeStyle = opt.reku ? th.reku : mische(th.ring2, th.ring, f);
                    c.lineWidth = bw;
                    c.beginPath();
                    c.arc(x, y, r, Math.max(sa, anf), Math.min(sb, ende));
                    c.stroke();
                }
            } else {
                if (th.glanz > 0) {
                    c.save();
                    c.shadowColor = farbe;
                    c.shadowBlur = r * 0.18 * th.glanz;
                }
                if (th.ring2 !== th.ring && !opt.reku) {
                    var gx = c.createLinearGradient(x - r, y + r, x + r, y - r);
                    gx.addColorStop(0, th.ring2);
                    gx.addColorStop(1, th.ring);
                    c.strokeStyle = gx;
                } else {
                    c.strokeStyle = farbe;
                }
                c.lineWidth = bw;
                c.beginPath();
                c.arc(x, y, r, anf, ende);
                c.stroke();
                if (th.glanz > 0) c.restore();
            }
            // Zeigerkopf
            var kx = x + Math.cos(a1) * r, ky = y + Math.sin(a1) * r;
            c.fillStyle = th.stil === 'fein' ? farbe : th.fg;
            c.beginPath();
            c.arc(kx, ky, bw * (th.stil === 'fein' ? 0.9 : 0.42), 0, TAU);
            c.fill();
        }
        // Nullmarke bei geteilten Skalen
        if (nullAnteil > 0) {
            var an = von + spanne * nullAnteil;
            c.strokeStyle = th.dim;
            c.lineWidth = Math.max(1, r * 0.02);
            c.beginPath();
            c.moveTo(x + Math.cos(an) * (r - bw), y + Math.sin(an) * (r - bw));
            c.lineTo(x + Math.cos(an) * (r + bw), y + Math.sin(an) * (r + bw));
            c.stroke();
        }
        c.restore();
    }

    function hex(h) {
        var n = parseInt(h.slice(1), 16);
        return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
    }
    function mische(a, b, f) {
        var x = hex(a), y = hex(b);
        return 'rgb(' + Math.round(x[0] + (y[0] - x[0]) * f) + ',' + Math.round(x[1] + (y[1] - x[1]) * f) + ',' +
            Math.round(x[2] + (y[2] - x[2]) * f) + ')';
    }

    function akkuBalken(c, x, y, w, h, th, soc) {
        var r = h / 2;
        c.save();
        rund(c, x, y, w, h, r);
        c.fillStyle = th.spur;
        c.fill();
        if (zahl(soc)) {
            var f = clamp(soc / 100, 0, 1);
            var farbe = soc <= 15 ? th.warn : th.ring;
            if (f > 0) {
                rund(c, x, y, Math.max(h, w * f), h, r);
                if (th.ring2 !== th.ring && soc > 15) {
                    var g = c.createLinearGradient(x, 0, x + w, 0);
                    g.addColorStop(0, th.ring2);
                    g.addColorStop(1, th.ring);
                    c.fillStyle = g;
                } else {
                    c.fillStyle = farbe;
                }
                c.fill();
            }
        }
        // Viertelmarken
        c.fillStyle = th.bg1;
        for (var i = 1; i < 4; i++) c.fillRect(x + w * i / 4 - 1, y, 2, h);
        c.restore();
    }

    function rund(c, x, y, w, h, r) {
        r = Math.min(r, h / 2, w / 2);
        c.beginPath();
        c.moveTo(x + r, y);
        c.arcTo(x + w, y, x + w, y + h, r);
        c.arcTo(x + w, y + h, x, y + h, r);
        c.arcTo(x, y + h, x, y, r);
        c.arcTo(x, y, x + w, y, r);
        c.closePath();
    }

    function uhr(jetzt) {
        return ('0' + jetzt.getHours()).slice(-2) + ':' + ('0' + jetzt.getMinutes()).slice(-2);
    }

    // ------------------------------------------------------------ Teile der Fläche

    function kopfzeile(c, w, h, u, th, d, jetzt) {
        var y = u * 7;
        text(c, uhr(jetzt), u * 4, y, u * 6.5, th.fg, { ausrichtung: 'left', gewicht: '500' });
        // Gang: alle vier, der aktive hervorgehoben.
        var gaenge = ['P', 'R', 'N', 'D'], gx = w / 2 - u * 10.5;
        for (var i = 0; i < gaenge.length; i++) {
            var an = d.gang === gaenge[i] || (gaenge[i] === 'D' && (d.gang === 'S' || d.gang === 'M'));
            text(c, an && gaenge[i] === 'D' && d.gang !== 'D' ? d.gang : gaenge[i], gx + i * u * 7, y,
                u * (an ? 6.5 : 5), an ? th.ring : th.leise, { gewicht: an ? '700' : '500' });
        }
        var rechts = [];
        if (d.navi && d.navi.richtung) rechts.push(d.navi.richtung);
        if (zahl(d.aussenC)) rechts.push(d.aussenC + '°C');
        text(c, rechts.join('   '), w - u * 4, y, u * 6, th.dim, { ausrichtung: 'right', gewicht: '500' });
    }

    function fusszeile(c, w, h, u, th, d) {
        var y = h - u * 8, bw = w * 0.36, bx = (w - bw) / 2;
        akkuBalken(c, bx, y - u * 1.6, bw, u * 3.2, th, d.soc);
        text(c, zahl(d.soc) ? Math.round(d.soc) + ' %' : '– %', bx - u * 3, y, u * 6, th.fg,
            { ausrichtung: 'right', gewicht: '600' });
        text(c, zahl(d.reichweiteKm) ? Math.round(d.reichweiteKm) + ' km' : '– km', bx + bw + u * 3, y, u * 6, th.fg,
            { ausrichtung: 'left', gewicht: '600' });
        if (zahl(d.kmStand)) {
            text(c, tausender(d.kmStand) + ' km', w - u * 4, y, u * 5.2, th.dim, { ausrichtung: 'right' });
        }
    }

    /** Mitte ohne Karte: Pfeil und Entfernung, sonst ruhige Reichweiten-Anzeige. */
    function mitte(c, x, y, bw, bh, u, th, d) {
        var n = d.navi;
        if (n) {
            pfeil(c, x, y - bh * 0.12, Math.min(bh * 0.55, bw * 0.5), n.typ, th.fg, true);
            text(c, entfernung(n.distanzM), x, y + bh * 0.25, u * 10, th.fg, { gewicht: th.ziffer, kursiv: th.kursiv });
            var rest = [];
            if (zahl(n.restM)) rest.push(entfernung(n.restM));
            if (zahl(n.restS)) rest.push(dauer(n.restS));
            if (rest.length) text(c, wort('ziel') + '  ' + rest.join('  ·  '), x, y + bh * 0.42, u * 5.4, th.dim);
        } else {
            text(c, 'PANOPTES', x, y - bh * 0.05, u * 5, th.leise, { gewicht: '600', familie: SANS });
            text(c, wort('keine_route'), x, y + bh * 0.12, u * 4.2, th.leise);
        }
    }

    /** Leistungs-Skala, wächst mit dem gesehenen Höchstwert (alle BYD-Modelle). */
    function kwSkala(st, kw) {
        if (zahl(kw) && Math.abs(kw) > st.kwMax * 0.95) st.kwMax = Math.min(600, Math.ceil(Math.abs(kw) * 1.1 / 50) * 50);
        return st.kwMax;
    }

    function ringKw(c, x, y, r, u, th, d, st) {
        var max = kwSkala(st, d.kw), regMax = max / 3, nullA = regMax / (max + regMax);
        var kw = zahl(d.kw) ? d.kw : 0;
        ring(c, x, y, r, th, kw / (max + regMax), nullA, { reku: kw < 0, striche: 8 });
        text(c, zahl(d.kw) ? String(Math.round(Math.abs(kw))) : '–', x, y - r * 0.05, r * 0.62, th.fg,
            { gewicht: th.ziffer, kursiv: th.kursiv });
        text(c, kw < -0.5 ? 'kW  ↺' : 'kW', x, y + r * 0.42, r * 0.2, kw < -0.5 ? th.reku : th.dim);
    }

    function ringTempo(c, x, y, r, u, th, d) {
        var kmh = zahl(d.kmh) ? d.kmh : 0;
        ring(c, x, y, r, th, kmh / 200, 0, { striche: 10 });
        text(c, zahl(d.kmh) ? String(Math.round(kmh)) : '–', x, y - r * 0.05, r * 0.78, th.fg,
            { gewicht: th.ziffer, kursiv: th.kursiv });
        text(c, 'km/h', x, y + r * 0.45, r * 0.2, th.dim);
    }

    // ------------------------------------------------------------ Route (Mitte als Karte)

    function routeSkizze(c, x0, y0, bw, bh, u, th, d) {
        c.save();
        c.beginPath();
        rund(c, x0, y0, bw, bh, u * 4);
        c.clip();
        var bg = c.createLinearGradient(0, y0, 0, y0 + bh);
        bg.addColorStop(0, '#05080B');
        bg.addColorStop(1, '#0E1922');
        c.fillStyle = bg;
        c.fillRect(x0, y0, bw, bh);
        // Perspektive: Kamera hinter dem Auto, Blick voraus.
        // Kamera 120 m hinter dem Auto: das Auto sitzt bei 78 % unter dem Horizont, ±55 m sind auf seiner Höhe sichtbar.
        var cx = x0 + bw / 2, hor = y0 + bh * 0.16, abst = 120, ky0 = bh * 0.78 * abst, kx0 = bw * 1.1;
        function proj(x, y) {
            var z = y + abst;
            if (z < 1) z = 1;
            return [cx + x * kx0 / z, hor + ky0 / z];
        }
        // Boden-Raster
        c.strokeStyle = th.leise;
        c.globalAlpha = 0.5;
        c.lineWidth = 1;
        for (var gy = 0; gy <= 600; gy += 50) {
            var a = proj(-400, gy), b = proj(400, gy);
            c.beginPath(); c.moveTo(a[0], a[1]); c.lineTo(b[0], b[1]); c.stroke();
        }
        for (var gx = -400; gx <= 400; gx += 50) {
            var p = proj(gx, -abst + 2), q = proj(gx, 900);
            c.beginPath(); c.moveTo(p[0], p[1]); c.lineTo(q[0], q[1]); c.stroke();
        }
        c.globalAlpha = 1;
        var sk = d.navi && d.navi.skizze;
        if (sk && sk.length >= 4) {
            var pts = [];
            for (var i = 0; i + 1 < sk.length; i += 2) pts.push(proj(sk[i], sk[i + 1]));
            // Band: breiter Schatten, dann Linie im Verlauf.
            c.lineCap = 'round';
            c.lineJoin = 'round';
            c.strokeStyle = 'rgba(0,0,0,0.6)';
            c.lineWidth = u * 6;
            linie(c, pts);
            var lg = c.createLinearGradient(0, y0 + bh, 0, hor);
            lg.addColorStop(0, th.ring);
            lg.addColorStop(1, th.ring2);
            c.strokeStyle = lg;
            c.lineWidth = u * 3.2;
            if (th.glanz) { c.shadowColor = th.ring; c.shadowBlur = u * 3 * th.glanz; }
            linie(c, pts);
            c.shadowBlur = 0;
        } else if (!d.navi) {
            text(c, wort('keine_route'), cx, y0 + bh * 0.45, u * 4.4, th.dim);
        }
        // Auto-Pfeil unten
        var ap = proj(0, 0);
        c.fillStyle = th.fg;
        c.beginPath();
        c.moveTo(ap[0], ap[1] - u * 4.2);
        c.lineTo(ap[0] + u * 2.8, ap[1] + u * 2.4);
        c.lineTo(ap[0], ap[1] + u * 1.2);
        c.lineTo(ap[0] - u * 2.8, ap[1] + u * 2.4);
        c.closePath();
        c.fill();
        // Abdunkelung zum Horizont
        var fog = c.createLinearGradient(0, y0, 0, hor + bh * 0.12);
        fog.addColorStop(0, 'rgba(3,5,7,1)');
        fog.addColorStop(1, 'rgba(3,5,7,0)');
        c.fillStyle = fog;
        c.fillRect(x0, y0, bw, hor + bh * 0.12 - y0);
        c.restore();
        // Manöver-Karte oben in der Karte
        if (d.navi) {
            var kh = bh * 0.26, kw2 = Math.min(bw - u * 5, kh * 3.4), kx = x0 + u * 2.5, ky = y0 + u * 2.5;
            c.save();
            rund(c, kx, ky, kw2, kh, u * 3);
            c.fillStyle = 'rgba(12,20,26,0.92)';
            c.fill();
            c.strokeStyle = th.leise;
            c.lineWidth = 1;
            c.stroke();
            c.restore();
            pfeil(c, kx + kh * 0.6, ky + kh / 2, kh * 0.8, d.navi.typ, th.ring, false);
            text(c, entfernung(d.navi.distanzM), kx + kh * 1.2, ky + kh * 0.42, kh * 0.42, th.fg,
                { ausrichtung: 'left', gewicht: '700' });
            var r2 = [];
            if (zahl(d.navi.restM)) r2.push(entfernung(d.navi.restM));
            if (zahl(d.navi.restS)) r2.push(dauer(d.navi.restS));
            if (r2.length) text(c, r2.join(' · '), kx + kh * 1.2, ky + kh * 0.78, kh * 0.24, th.dim, { ausrichtung: 'left' });
        }
        c.strokeStyle = th.leise;
        c.lineWidth = 1;
        rund(c, x0, y0, bw, bh, u * 4);
        c.stroke();
    }

    function linie(c, pts) {
        c.beginPath();
        c.moveTo(pts[0][0], pts[0][1]);
        for (var i = 1; i < pts.length; i++) c.lineTo(pts[i][0], pts[i][1]);
        c.stroke();
    }

    // ------------------------------------------------------------ Horizont-Layout

    function horizont(c, w, h, u, th, d, st) {
        var hy = h * 0.66;
        // Großer Bogen über die ganze Breite: Tempo.
        // Kuppel: Mittelpunkt unter dem Horizont, die Enden liegen auf dem Horizont.
        var R = Math.min(w * 0.6, (hy - u * 14) / 0.38), cx = w / 2, cy = hy + R * 0.62;
        var halb = Math.acos(0.62), von = Math.PI * 1.5 - halb, bis = Math.PI * 1.5 + halb;
        c.save();
        c.lineCap = 'round';
        c.strokeStyle = th.spur;
        c.lineWidth = u * 2;
        c.beginPath(); c.arc(cx, cy, R, von, bis); c.stroke();
        var kmh = zahl(d.kmh) ? d.kmh : 0, f = clamp(kmh / 200, 0, 1);
        if (f > 0.001) {
            var g = c.createLinearGradient(cx - R, 0, cx + R, 0);
            g.addColorStop(0.2, th.ring);
            g.addColorStop(0.8, th.ring2);
            c.strokeStyle = g;
            c.shadowColor = th.ring;
            c.shadowBlur = u * 4 * th.glanz;
            c.beginPath(); c.arc(cx, cy, R, von, von + (bis - von) * f); c.stroke();
            c.shadowBlur = 0;
        }
        // Skalenpunkte alle 20 km/h
        c.fillStyle = th.dim;
        for (var i = 0; i <= 10; i++) {
            var a = von + (bis - von) * i / 10;
            c.beginPath();
            c.arc(cx + Math.cos(a) * (R - u * 3.4), cy + Math.sin(a) * (R - u * 3.4), u * (i % 5 === 0 ? 0.7 : 0.4), 0, TAU);
            c.fill();
        }
        c.restore();
        // Tempo groß in der Mitte
        text(c, zahl(d.kmh) ? String(Math.round(kmh)) : '–', cx, hy - h * 0.19, h * 0.3, th.fg,
            { gewicht: th.ziffer, familie: SANS });
        text(c, 'km/h', cx, hy - h * 0.035, u * 5.4, th.dim);
        // Linker Flügel: Leistung als Balken auf dem Horizont.
        var max = kwSkala(st, d.kw), kw = zahl(d.kw) ? d.kw : 0;
        var lx = w * 0.06, lw = w * 0.26, ly = hy + u * 5;
        c.fillStyle = th.spur;
        c.fillRect(lx, ly, lw, u * 1.4);
        var nullX = lx + lw * 0.25;
        var px = kw >= 0 ? nullX + (lw * 0.75) * clamp(kw / max, 0, 1) : nullX - lw * 0.25 * clamp(-kw / (max / 3), 0, 1);
        c.fillStyle = kw < 0 ? th.reku : th.ring;
        c.fillRect(Math.min(nullX, px), ly, Math.abs(px - nullX), u * 1.4);
        c.fillStyle = th.dim;
        c.fillRect(nullX - 1, ly - u * 1, 2, u * 3.4);
        text(c, (zahl(d.kw) ? Math.round(kw) : '–') + ' kW', lx, ly + u * 7, u * 6, kw < -0.5 ? th.reku : th.fg,
            { ausrichtung: 'left', gewicht: '500' });
        // Rechter Flügel: Akku und Reichweite.
        var rx = w * 0.68, rw = w * 0.26;
        akkuBalken(c, rx, ly, rw, u * 1.4, th, d.soc);
        text(c, (zahl(d.soc) ? Math.round(d.soc) : '–') + ' %', rx + rw, ly + u * 7, u * 6, th.fg,
            { ausrichtung: 'right', gewicht: '500' });
        text(c, zahl(d.reichweiteKm) ? Math.round(d.reichweiteKm) + ' km' : '', rx, ly + u * 7, u * 5.4, th.dim,
            { ausrichtung: 'left' });
        // Navi unter dem Horizont, mittig.
        if (d.navi) {
            pfeil(c, cx - u * 9, hy + u * 12, u * 13, d.navi.typ, th.ring, false);
            text(c, entfernung(d.navi.distanzM), cx - u * 1, hy + u * 12, u * 7.5, th.fg,
                { ausrichtung: 'left', gewicht: '500' });
        } else if (zahl(d.kmStand)) {
            text(c, tausender(d.kmStand) + ' km', cx, hy + u * 12, u * 5.2, th.dim);
        }
    }

    // ------------------------------------------------------------ Eigenes Design (0.1.41 „Tacho gestalten“)
    // Gleiche Regeln wie TachoEigen.java: feste Erlaubnislisten, Tempo Pflicht auf großem Platz,
    // Ziffern (Tempo, Gang) mit mindestens 4,5:1 Kontrast, sonst Standardfarben.

    var E = {
        FORMAT: 'panoptes-tacho-design',
        VERSION: 1,
        MIN_KONTRAST: 4.5,
        MAX_ZEICHEN: 40000,
        FARBEN: ['hintergrund', 'ziffern', 'zeiger', 'akzent'],
        SCHRIFTEN: ['schmal', 'normal', 'breit'],
        ZEIGER: ['nadel', 'balken', 'zahl'],
        GROSS: ['links', 'mitte', 'rechts'],
        KLEIN: ['oben_links', 'oben_mitte', 'oben_rechts', 'unten_links', 'unten_mitte', 'unten_rechts'],
        ANZEIGEN: ['tempo', 'akku', 'reichweite', 'leistung', 'gang', 'uhr', 'aussen', 'navi', 'kmstand', 'leer'],
        NUR_GROSS: ['tempo', 'navi'],
        // 0.1.44 (E1) Version 2 (freier Editor), gleiche Werte wie TachoFrei.java
        VERSION_FREI: 2,
        BREITE: 1000,
        HOEHE: 450,
        MIN_GROESSE: 4,
        MAX_ELEMENTE: 40,
        MAX_BILD: 24000,
        SCHLEIER: 0.7,
        // 0.1.43.16: eigener, schwächerer Schleier nur über dem Kartenbild (Straßen gut lesbar). Route, Auto, Namensnennung
        // und alle Infoelemente auf der Karte liegen dafür auf einer eigenen Unterlage in der Farbe der Fläche dahinter.
        SCHLEIER_KARTE: 0.35,
        TEMPO_MIN_HOEHE: 90,
        TEMPO_MIN_BREITE: 150,
        TYPEN: ['rund', 'zahl', 'balken', 'gang', 'navi', 'uhr', 'karte', 'app', 'ring', 'linie', 'flaeche', 'verlauf',
            'reifen', 'verbrauch', 'limit', 'medien', 'naviinfo', 'blitzer', 'waechter',
            // Version 3 (05.12.2026, TACHO_FORMAT_V3_ELEMENTE.md): neue Elemente
            'segmente', 'leds', 'symbol', 'text', 'modus', 'kamera'],
        // 0.1.43.30 Navi im Tacho: naviinfo (Pfeil, Entfernung, Straße, Quelle) und blitzer, gleiche Regeln wie TachoFrei.java (Format 2)
        // 0.1.43.30: 'waechter' = Meldung „Während du weg warst“ (TachoWaechter.java)
        VERSION_V3: 3,
        V3_TYPEN: ['segmente', 'leds', 'symbol', 'text', 'modus', 'kamera'],
        SEGMENT_WERTE: ['leistung', 'akku', 'tempo', 'reichweite', 'akkutemp'],
        LED_WERTE: ['leistung', 'akku', 'tempo'],
        SYMBOLE: ['akku', 'akkutemp', 'thermometer', 'blitz', 'blatt', 'stecker', 'reifen', 'tacho', 'uhr', 'navi', 'musik', 'auto', 'gang', 'limit'],
        SYMBOL_FORMEN: ['frei', 'kachel', 'kreis'],
        WOERTER: ['akku', 'reichweite', 'leistung', 'verbrauch', 'tempo', 'limit', 'gang', 'uhr', 'aussen', 'akkutemp', 'reifendruck',
            'kmstand', 'navi', 'medien', 'laden', 'rekuperation', 'fahrmodus'],
        MODI: ['eco', 'normal', 'sport', 'schnee'],
        MAX_TEXT: 20,
        KAMERA_MIN_BREITE: 240,
        KAMERA_MIN_HOEHE: 135,
        KAMERA_MAX_RAHMEN: 12,
        // 0.1.43.28: neue Werte (Reifendruck, Verbrauch, Tempolimit, Medien), gleiche Regeln wie TachoFrei.java
        VERBRAUCH_ARTEN: ['beide', 'fahrt', 'gleitend'],
        FORMEN: ['ring', 'linie', 'flaeche', 'verlauf'],
        RUND_WERTE: ['tempo', 'leistung', 'akku', 'akkutemp'],
        ZAHL_WERTE: ['tempo', 'leistung', 'akku', 'reichweite', 'aussen', 'kmstand', 'akkutemp'],
        BALKEN_WERTE: ['leistung', 'akku', 'akkutemp'],
        // 0.1.43.9 (T1) Karte: höchstens einmal, Mindestgröße, Blick fahrtrichtungs- oder nordoben
        KARTE_BLICKE: ['fahrt', 'nord'],
        KARTE_MIN_BREITE: 200,
        KARTE_MIN_HOEHE: 120,
        KARTE_MAX_RAHMEN: 12,
        ZEIGERFORMEN: ['nadel', 'balken', 'ring'],
        RICHTUNGEN: ['waagrecht', 'senkrecht'],
        AUSRICHTUNGEN: ['links', 'mitte', 'rechts'],
        HG_ARTEN: ['farbe', 'verlauf'],
        // 0.1.43.31 Hintergrund-Vorlagen (Designer-Kit Satz 1, tacho-hintergruende.js; Kern TachoHintergruende.NAMEN gleich).
        // Namen nie umbenennen oder neu belegen, neue hinten anhängen.
        HG_VORLAGEN: ['carbon', 'metall', 'leder', 'riffelblech', 'granit', 'holz', 'hoehenlinien', 'berge', 'sterne', 'nachtstrasse',
            'aurora', 'nebel', 'hexagon', 'rennstreifen', 'retro', 'punktraster', 'wellen', 'platine', 'facetten', 'dunkelblau'],
        // Stil-Paket (05.12.2026, Alfred nach DashArc-Vergleich: „alles einbauen was uns fehlt“), alles statisch, Format v3:
        // leuchten 1–3 (ruhiger Schein), rund.stil metall + rund.striche fein, Schrift sport (kursiv, fett), Hintergrund-Form
        // kombi (Umriss eines Kombi-Instruments), flaeche.schraeg (schräge Kachel), reifen.form auto (Auto-Draufsicht).
        SCHRIFTEN_FREI: ['schmal', 'normal', 'breit', 'sport'],
        LEUCHTEN_MAX: 3,
        LEUCHT_TYPEN: ['rund', 'zahl', 'gang', 'uhr', 'modus', 'text', 'segmente', 'leds', 'balken', 'ring', 'linie', 'symbol', 'navi'],
        RUND_STILE: ['flach', 'metall'],
        STRICHE: ['normal', 'fein'],
        HG_FORMEN: ['rechteck', 'kombi'],
        SCHRAEG_MAX: 30,
        REIFEN_FORMEN: ['zahlen', 'auto'],
        // Umriss „kombi“ in Einheiten (Vieleck, Kern TachoFrei.KOMBI gleich); außerhalb ist es schwarz
        KOMBI: [30, 40, 150, 22, 300, 12, 500, 8, 700, 12, 850, 22, 970, 40, 992, 200, 990, 320, 962, 418, 930, 444,
            70, 444, 38, 418, 10, 320, 8, 200],
        // 0.1.43.9 (T2) App-Fenster: höchstens eins, Mindestgröße, nie über der Geschwindigkeit (wie TachoFrei.java)
        APP_MIN_BREITE: 300,
        APP_MIN_HOEHE: 180,
        APP_MAX_RAHMEN: 12
    };
    var SPORT = "'Roboto Condensed','sans-serif-condensed','Arial Narrow','Helvetica Neue',sans-serif ";   // Leerzeichen = Marke
    var FAMILIEN = {
        schmal: COND,
        normal: SANS,
        breit: "Verdana,'DejaVu Sans','Roboto',sans-serif",
        sport: SPORT
    };
    var HEXFARBE = /^#[0-9A-Fa-f]{6}$/;

    function standardPlaetze() {
        return {
            links: 'leistung', mitte: 'navi', rechts: 'tempo',
            oben_links: 'uhr', oben_mitte: 'gang', oben_rechts: 'aussen',
            unten_links: 'akku', unten_mitte: 'reichweite', unten_rechts: 'kmstand'
        };
    }

    /** Ausgangspunkt „Kopie bearbeiten“: Farben eines fertigen Designs, Standard-Anordnung. */
    function vorlage(dsg) {
        var n = DESIGNS.indexOf(dsg) >= 0 ? dsg : 'klar', th = THEMEN[n], x = EXTRA[n] || {};
        var p = standardPlaetze(), k;
        if (x.plaetze) for (k in x.plaetze) if (p.hasOwnProperty(k)) p[k] = x.plaetze[k];
        return {
            format: E.FORMAT, version: E.VERSION, basis: n,
            farben: { hintergrund: th.bg0, ziffern: th.fg, zeiger: th.ring, akzent: th.ring2 === th.ring ? th.reku : th.ring2 },
            schrift: x.schrift || (n === 'horizont' ? 'normal' : 'schmal'),
            zeiger: x.zeiger || (n === 'nacht' ? 'nadel' : 'balken'),
            plaetze: p
        };
    }

    function standardEigen() { return vorlage('klar'); }

    function helligkeit(h) {
        var x = hex(h), s = 0, gew = [0.2126, 0.7152, 0.0722];
        for (var i = 0; i < 3; i++) {
            var k = x[i] / 255;
            s += gew[i] * (k <= 0.03928 ? k / 12.92 : Math.pow((k + 0.055) / 1.055, 2.4));
        }
        return s;
    }

    /** WCAG-Kontrast zweier Farben #RRGGBB (1..21). */
    function kontrast(a, b) {
        if (!HEXFARBE.test(a || '') || !HEXFARBE.test(b || '')) return 1;
        var la = helligkeit(a), lb = helligkeit(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    function wahl(v, liste, sonst) {
        var s = typeof v === 'string' ? v.trim().toLowerCase() : '';
        return liste.indexOf(s) >= 0 ? s : sonst;
    }

    /**
     * Prüft ein Design gegen die Erlaubnislisten. null = kein Design (falsches Format/Version).
     * Sonst { eigen, warnungen } mit vollständigem, sicherem Design.
     */
    function pruefeEigen(roh) {
        if (!roh || typeof roh !== 'object') return null;
        if (roh.format !== undefined && roh.format !== E.FORMAT) return null;
        if (roh.version === E.VERSION_FREI || roh.version === E.VERSION_V3) return pruefeFrei(roh);   // 0.1.44 (E1), v3 05.12.2026
        if (roh.version !== undefined && roh.version !== E.VERSION) return null;
        var std = standardEigen(), warn = [], i;
        var f = {}, rf = roh.farben && typeof roh.farben === 'object' ? roh.farben : null, falsch = false;
        for (i = 0; i < E.FARBEN.length; i++) {
            var k = E.FARBEN[i], v = rf ? rf[k] : undefined;
            if (typeof v === 'string' && HEXFARBE.test(v)) f[k] = v.toUpperCase();
            else { f[k] = std.farben[k]; if (rf && v !== undefined) falsch = true; }
        }
        if (falsch) warn.push('farbe_ungueltig');
        if (kontrast(f.ziffern, f.hintergrund) < E.MIN_KONTRAST) {
            f = {};
            for (i = 0; i < E.FARBEN.length; i++) f[E.FARBEN[i]] = std.farben[E.FARBEN[i]];
            warn.push('kontrast');
        }
        var rp = roh.plaetze && typeof roh.plaetze === 'object' ? roh.plaetze : {};
        var plaetze = {}, belegt = {}, alle = E.GROSS.concat(E.KLEIN);
        for (i = 0; i < alle.length; i++) {
            var p = alle[i], a = wahl(rp[p], E.ANZEIGEN, 'leer');
            if (E.KLEIN.indexOf(p) >= 0 && E.NUR_GROSS.indexOf(a) >= 0) a = 'leer';
            if (a !== 'leer' && belegt[a]) a = 'leer';
            belegt[a] = true;
            plaetze[p] = a;
        }
        if (!belegt.tempo) { plaetze.rechts = 'tempo'; warn.push('tempo_pflicht'); }
        return {
            eigen: {
                format: E.FORMAT, version: E.VERSION, basis: wahl(roh.basis, DESIGNS, 'klar'), farben: f,
                schrift: wahl(roh.schrift, E.SCHRIFTEN, std.schrift), zeiger: wahl(roh.zeiger, E.ZEIGER, std.zeiger),
                plaetze: plaetze
            },
            warnungen: warn
        };
    }

    /** Farbsatz für den Renderer aus den vier gewählten Farben. */
    function eigenThema(e) {
        var f = e.farben;
        return {
            bg0: f.hintergrund, bg1: f.hintergrund, fg: f.ziffern,
            dim: mische(f.ziffern, f.hintergrund, 0.42), leise: mische(f.ziffern, f.hintergrund, 0.72),
            spur: mische(f.ziffern, f.hintergrund, 0.86), ring: f.zeiger, ring2: f.zeiger, reku: f.akzent,
            warn: '#FFB547', glanz: 0, ziffer: e.schrift === 'breit' ? '700' : '600', kursiv: false,
            stil: 'glatt', familie: FAMILIEN[e.schrift] || COND
        };
    }

    /** Wert, Einheit und Anteil (0..1, null = ohne Skala) einer Anzeige. */
    function anzeigeWert(a, d, st, jetzt) {
        switch (a) {
            case 'tempo': return { t: zahl(d.kmh) ? String(Math.round(d.kmh)) : '–', e: 'km/h', anteil: (zahl(d.kmh) ? d.kmh : 0) / 200, nullA: 0 };
            case 'akku': return { t: zahl(d.soc) ? String(Math.round(d.soc)) : '–', e: '%', anteil: (zahl(d.soc) ? d.soc : 0) / 100, nullA: 0 };
            case 'leistung': {
                var max = kwSkala(st, d.kw), reg = max / 3, kw = zahl(d.kw) ? d.kw : 0;
                return { t: zahl(d.kw) ? String(Math.round(Math.abs(kw))) : '–', e: kw < -0.5 ? 'kW  ↺' : 'kW',
                    anteil: kw / (max + reg), nullA: reg / (max + reg), reku: kw < 0 };
            }
            case 'reichweite': return { t: zahl(d.reichweiteKm) ? String(Math.round(d.reichweiteKm)) : '–', e: 'km', anteil: null };
            case 'gang': return { t: d.gang || '–', e: '', anteil: null, gang: true };
            case 'uhr': return { t: uhr(jetzt), e: '', anteil: null };
            case 'aussen': return { t: zahl(d.aussenC) ? d.aussenC + '°' : '–', e: 'C', anteil: null };
            case 'kmstand': return { t: zahl(d.kmStand) ? tausender(d.kmStand) : '–', e: 'km', anteil: null };
            default: return null;
        }
    }

    function nadel(c, x, y, r, th, anteil, nullA) {
        var von = Math.PI * 0.75, spanne = Math.PI * 1.5;
        c.save();
        c.lineCap = 'round';
        c.strokeStyle = th.spur;
        c.lineWidth = Math.max(2, r * 0.035);
        c.beginPath();
        c.arc(x, y, r, von, von + spanne);
        c.stroke();
        c.strokeStyle = th.leise;
        c.lineWidth = Math.max(1, r * 0.02);
        for (var i = 0; i <= 10; i++) {
            var a = von + spanne * i / 10, r2 = r - r * (i % 2 === 0 ? 0.14 : 0.08);
            c.beginPath();
            c.moveTo(x + Math.cos(a) * r, y + Math.sin(a) * r);
            c.lineTo(x + Math.cos(a) * r2, y + Math.sin(a) * r2);
            c.stroke();
        }
        var w = von + spanne * clamp(nullA + anteil, 0, 1);
        c.strokeStyle = th.ring;
        c.lineWidth = Math.max(3, r * 0.05);
        c.beginPath();
        c.moveTo(x + Math.cos(w) * r * 0.12, y + Math.sin(w) * r * 0.12);
        c.lineTo(x + Math.cos(w) * r * 0.92, y + Math.sin(w) * r * 0.92);
        c.stroke();
        c.fillStyle = th.ring;
        c.beginPath();
        c.arc(x, y, r * 0.07, 0, TAU);
        c.fill();
        c.restore();
    }

    function grossPlatz(c, a, x, y, r, bw, bh, u, th, d, st, jetzt, zeiger) {
        if (a === 'leer') return;
        if (a === 'navi') { mitte(c, x, y, bw, bh, u, th, d); return; }
        var v = anzeigeWert(a, d, st, jetzt);
        if (!v) return;
        var opt = { gewicht: th.ziffer, familie: th.familie };
        var skala = v.anteil !== null && zeiger !== 'zahl';
        if (skala && zeiger === 'nadel') {
            nadel(c, x, y, r, th, v.anteil, v.nullA || 0);
            text(c, v.t, x, y + r * 0.42, r * 0.42, th.fg, opt);
            text(c, v.e, x, y + r * 0.72, r * 0.17, v.reku ? th.reku : th.dim, { familie: th.familie });
            return;
        }
        if (skala) ring(c, x, y, r, th, v.anteil, v.nullA || 0, { reku: v.reku, striche: 10 });
        text(c, v.t, x, y - r * 0.05, r * (v.gang ? 0.9 : v.t.length > 4 ? 0.48 : 0.74), th.fg, opt);
        if (v.e) text(c, v.e, x, y + r * 0.45, r * 0.2, v.reku ? th.reku : th.dim, { familie: th.familie });
    }

    function kleinPlatz(c, a, x, y, aus, u, th, d, st, jetzt) {
        if (a === 'leer') return;
        var v = anzeigeWert(a, d, st, jetzt);
        if (!v) return;
        var s = v.e ? v.t + (v.e === 'C' ? 'C' : ' ' + v.e) : v.t;
        // Gang in Ziffernfarbe (Kontrast geprüft), alles andere ruhiger.
        text(c, s, x, y, u * (v.gang ? 7 : 6), v.gang || a === 'uhr' ? th.fg : th.dim,
            { ausrichtung: aus, gewicht: v.gang ? '700' : '600', familie: th.familie });
    }

    function zeichneEigen(c, w, h, u, roh, d, st, jetzt) {
        // roh ist schon in setze()/eigen() geprüft; ohne Design gilt der Standard.
        var e = roh && roh.farben && roh.plaetze ? roh : standardEigen(), th = eigenThema(e), p = e.plaetze;
        c.fillStyle = th.bg0;
        c.fillRect(0, 0, w, h);
        var oben = u * 7, unten = h - u * 8, rand = u * 4;
        var xs = [rand, w / 2, w - rand], aus = ['left', 'center', 'right'];
        for (var i = 0; i < 3; i++) {
            kleinPlatz(c, p[E.KLEIN[i]], xs[i], oben, aus[i], u, th, d, st, jetzt);
            kleinPlatz(c, p[E.KLEIN[i + 3]], xs[i], unten, aus[i], u, th, d, st, jetzt);
        }
        var cy = h * 0.53, r = Math.min(h * 0.31, w * 0.135);
        var lx = Math.max(r * 1.25, w * 0.17), rx = w - lx;
        var mittelBreite = (rx - lx) - r * 2.6;
        grossPlatz(c, p.links, lx, cy, r, r * 2.4, h * 0.62, u, th, d, st, jetzt, e.zeiger);
        grossPlatz(c, p.mitte, w / 2, cy, Math.min(r, mittelBreite / 2.2), mittelBreite, h * 0.62, u, th, d, st, jetzt, e.zeiger);
        grossPlatz(c, p.rechts, rx, cy, r, r * 2.4, h * 0.62, u, th, d, st, jetzt, e.zeiger);
    }

    // ------------------------------------------------------------ 0.1.44 (E1) Freier Editor: Version 2
    // Elemente frei auf einer Fläche E.BREITE × E.HOEHE (Format des Fahrerdisplays). Gleiche Regeln wie
    // TachoFrei.java (Vertragstest TachoFreiTest): Erlaubnislisten, Tempo genau einmal und groß genug,
    // Kontrast je Element zur Fläche dahinter, nichts außerhalb des Bildes, Bild nur klein und mit Schleier.

    function liste2(v, l, sonst) { return typeof v === 'string' && l.indexOf(v.trim().toLowerCase()) >= 0 ? v.trim().toLowerCase() : sonst; }
    function klemme(v, a, b) { return v < a ? a : v > b ? b : v; }
    function ganz(o, k, sonst) {
        var v = o[k];
        if (typeof v !== 'number' || !isFinite(v)) return sonst;
        return Math.max(-100000, Math.min(100000, Math.round(v)));
    }
    function farbe2(o, k, sonst, warn) {
        var v = o ? o[k] : undefined;
        if (typeof v === 'string' && HEXFARBE.test(v)) return v.toUpperCase();
        if (o && v !== undefined && warn.indexOf('farbe_ungueltig') < 0) warn.push('farbe_ungueltig');
        return sonst;
    }
    /** Lineare Mischung #RRGGBB (wie TachoFrei.mische). */
    function mischeHex(a, b, t) {
        t = clamp(t, 0, 1);
        var x = hex(a), y = hex(b), s = '#';
        for (var i = 0; i < 3; i++) {
            var k = Math.floor(x[i] + (y[i] - x[i]) * t + 0.5).toString(16).toUpperCase();
            s += k.length < 2 ? '0' + k : k;
        }
        return s;
    }
    function skalaStd(w) { return w === 'tempo' ? [0, 200] : w === 'leistung' ? [-50, 150] : w === 'akkutemp' ? [-20, 60] : w === 'reichweite' ? [0, 500] : [0, 100]; }
    /** Die Pflicht-Geschwindigkeit ist ein Rundinstrument oder eine Zahl (v3: Segmente/LEDs mit Tempo zählen nicht). */
    /** Freies Design (Version 2 oder 3, Elemente statt fester Plätze)? */
    function frei(e) { return !!e && (e.version === E.VERSION_FREI || e.version === E.VERSION_V3); }
    function istTempo(e) { return e.wert === 'tempo' && (e.typ === 'rund' || e.typ === 'zahl'); }
    function infoTyp(t) { return E.FORMEN.indexOf(t) < 0 && t !== 'app' && t !== 'kamera'; }
    /** Farbfelder mit Information je Element (Kontrastprüfung). v3: segmente/leds prüfen akzent und akzent2. */
    function infoFelder(x) {
        if (x.typ === 'balken') return ['akzent'];
        if (x.typ === 'segmente' || x.typ === 'leds') return x.akzent2 ? ['akzent', 'akzent2'] : ['akzent'];
        return ['farbe'];
    }
    /** Braucht das Design Version 3? (neues Element, neuer Wert oder neues Feld) */
    function istV3(el) {
        for (var i = 0; i < el.length; i++) {
            var e = el[i];
            if (E.V3_TYPEN.indexOf(e.typ) >= 0 || e.wert === 'akkutemp') return true;
            if (e.zahlen !== undefined || e.zone !== undefined || e.rand !== undefined) return true;
            if (e.typ === 'rund' && e.akzent2 !== undefined) return true;
            // Stil-Paket
            if (e.leuchten !== undefined || e.stil !== undefined || e.striche !== undefined || e.schraeg !== undefined) return true;
            if (e.schrift === 'sport' || (e.typ === 'reifen' && e.form !== undefined)) return true;
        }
        return false;
    }
    function hexOder(o, k, warn) {
        var v = o[k];
        if (v === undefined) return undefined;
        if (typeof v === 'string' && HEXFARBE.test(v)) return v.toUpperCase();
        if (warn.indexOf('farbe_ungueltig') < 0) warn.push('farbe_ungueltig');
        return undefined;
    }
    var PAKET_RE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/;
    function paketName(p) {
        var s = typeof p === 'string' ? p.replace(/^\s+|\s+$/g, '') : '';
        return s.length <= 120 && PAKET_RE.test(s) ? s : '';
    }
    function ueberlappt(a, b) { return a.x < b.x + b.b && b.x < a.x + a.b && a.y < b.y + b.h && b.y < a.y + a.h; }
    /** 0.1.43.9 (T2): App-Fenster höchstens einmal, Mindestgröße, nie über der Geschwindigkeit (sonst fällt es weg). */
    function appPruefen(el, warn) {
        var app = -1, i;
        for (i = 0; i < el.length; i++) {
            if (el[i].typ !== 'app') continue;
            if (app < 0) { app = i; continue; }
            el.splice(i--, 1);
            if (warn.indexOf('app_einmal') < 0) warn.push('app_einmal');
        }
        if (app < 0) return;
        var a = el[app];
        if (a.b < E.APP_MIN_BREITE || a.h < E.APP_MIN_HOEHE) {
            var nb = Math.max(a.b, E.APP_MIN_BREITE), nh = Math.max(a.h, E.APP_MIN_HOEHE);
            var cx = a.x + Math.floor(a.b / 2), cy = a.y + Math.floor(a.h / 2);
            a.b = nb; a.h = nh;
            a.x = klemme(cx - Math.floor(nb / 2), 0, E.BREITE - nb);
            a.y = klemme(cy - Math.floor(nh / 2), 0, E.HOEHE - nh);
            warn.push('app_groesse');
        }
        for (i = 0; i < el.length; i++) {
            if (!istTempo(el[i]) || !ueberlappt(a, el[i])) continue;
            el.splice(el.indexOf(a), 1);
            warn.push('app_tempo');
            return;
        }
    }

    /** v3: Kamera-Feld höchstens einmal, Mindestgröße, nie über der Geschwindigkeit (sonst fällt es weg), wie appPruefen. */
    function kameraPruefen(el, warn) {
        var k = -1, i;
        for (i = 0; i < el.length; i++) {
            if (el[i].typ !== 'kamera') continue;
            if (k < 0) { k = i; continue; }
            el.splice(i--, 1);
            if (warn.indexOf('kamera_einmal') < 0) warn.push('kamera_einmal');
        }
        if (k < 0) return;
        var a = el[k];
        if (a.b < E.KAMERA_MIN_BREITE || a.h < E.KAMERA_MIN_HOEHE) {
            var nb = Math.max(a.b, E.KAMERA_MIN_BREITE), nh = Math.max(a.h, E.KAMERA_MIN_HOEHE);
            var cx = a.x + Math.floor(a.b / 2), cy = a.y + Math.floor(a.h / 2);
            a.b = nb; a.h = nh;
            a.x = klemme(cx - Math.floor(nb / 2), 0, E.BREITE - nb);
            a.y = klemme(cy - Math.floor(nh / 2), 0, E.HOEHE - nh);
            warn.push('kamera_groesse');
        }
        for (i = 0; i < el.length; i++) {
            if (!istTempo(el[i]) || !ueberlappt(a, el[i])) continue;
            el.splice(el.indexOf(a), 1);
            warn.push('kamera_tempo');
            return;
        }
    }

    var BILD_RE = /^data:image\/(jpeg|png);base64,[A-Za-z0-9+\/]+={0,2}$/;
    function bildOk(s) {
        if (typeof s !== 'string' || s.length > E.MAX_BILD || !BILD_RE.test(s)) return false;
        try {
            var d = atob(s.slice(s.indexOf(',') + 1));
            if (s.indexOf('data:image/jpeg') === 0) return d.length > 3 && d.charCodeAt(0) === 0xFF && d.charCodeAt(1) === 0xD8 && d.charCodeAt(2) === 0xFF;
            return d.length > 8 && d.charCodeAt(0) === 0x89 && d.charAt(1) === 'P' && d.charAt(2) === 'N' && d.charAt(3) === 'G';
        } catch (x) { return false; }
    }

    /** Stil-Paket: optionale Felder, nur gespeichert, wenn sie vom Standard abweichen (dann ist das Design v3). */
    function stilPruefen(r, e) {
        if (E.LEUCHT_TYPEN.indexOf(e.typ) >= 0) {
            var l = klemme(ganz(r, 'leuchten', 0), 0, E.LEUCHTEN_MAX);
            if (l > 0) e.leuchten = l;
        }
        if (e.typ === 'rund') {
            if (liste2(r.stil, E.RUND_STILE, 'flach') === 'metall') e.stil = 'metall';
            if (liste2(r.striche, E.STRICHE, 'normal') === 'fein') e.striche = 'fein';
        }
        if (e.typ === 'flaeche') {
            var sch = klemme(ganz(r, 'schraeg', 0), -E.SCHRAEG_MAX, E.SCHRAEG_MAX);
            if (sch !== 0) e.schraeg = sch;
        }
        if (e.typ === 'reifen' && liste2(r.form, E.REIFEN_FORMEN, 'zahlen') === 'auto') e.form = 'auto';
    }

    /** Liegt der Punkt im Umriss „kombi“? (Strahlverfahren, wie TachoFrei.imKombi) */
    function imKombi(x, y) {
        var p = E.KOMBI, n = p.length / 2, drin = false;
        for (var i = 0, j = n - 1; i < n; j = i++) {
            var xi = p[2 * i], yi = p[2 * i + 1], xj = p[2 * j], yj = p[2 * j + 1];
            if ((yi > y) !== (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) drin = !drin;
        }
        return drin;
    }

    function elementPruefen(r, warn) {
        if (!r || typeof r !== 'object') return null;
        var typ = liste2(r.typ, E.TYPEN, '');
        if (!typ) return null;
        var e = { typ: typ };
        if (typ === 'rund' || typ === 'zahl' || typ === 'balken' || typ === 'segmente' || typ === 'leds') {
            var w = liste2(r.wert, typ === 'rund' ? E.RUND_WERTE : typ === 'zahl' ? E.ZAHL_WERTE : typ === 'balken' ? E.BALKEN_WERTE
                : typ === 'segmente' ? E.SEGMENT_WERTE : E.LED_WERTE, '');
            if (!w) return null;
            e.wert = w;
        }
        var b = klemme(ganz(r, 'b', 200), E.MIN_GROESSE, E.BREITE), h = klemme(ganz(r, 'h', 120), E.MIN_GROESSE, E.HOEHE);
        e.x = klemme(ganz(r, 'x', 0), 0, E.BREITE - b);
        e.y = klemme(ganz(r, 'y', 0), 0, E.HOEHE - h);
        e.b = b; e.h = h;
        e.farbe = farbe2(r, 'farbe', '#FFFFFF', warn);
        if (typ === 'rund' || typ === 'balken') {
            if (typ === 'rund') e.form = liste2(r.form, E.ZEIGERFORMEN, 'ring');
            else e.richtung = liste2(r.richtung, E.RICHTUNGEN, 'waagrecht');
            var s = skalaStd(e.wert), mn = klemme(ganz(r, 'min', s[0]), -1000, 1000), mx = klemme(ganz(r, 'max', s[1]), -1000, 1000);
            if (mx <= mn) { mn = s[0]; mx = s[1]; }
            e.min = mn; e.max = mx;
            if (typ === 'rund') e.drehung = klemme(ganz(r, 'drehung', 0), -180, 180);
            e.akzent = farbe2(r, 'akzent', '#B5F23D', warn);
            if (typ === 'rund') e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
            if (typ === 'rund') {
                // v3: Skalenzahlen, Farbzone ab Wert, Verlauf des Bogens (nur wenn gesetzt)
                if (r.zahlen === true) e.zahlen = true;
                if (typeof r.zone === 'number' && isFinite(r.zone)) {
                    e.zone = klemme(ganz(r, 'zone', 0), e.min, e.max);
                    e.zonenfarbe = farbe2(r, 'zonenfarbe', '#FF4B3E', warn);
                }
                var a2 = hexOder(r, 'akzent2', warn);
                if (a2) e.akzent2 = a2;
            }
        } else if (typ === 'segmente' || typ === 'leds') {
            var sk = skalaStd(e.wert), smn = klemme(ganz(r, 'min', sk[0]), -1000, 1000), smx = klemme(ganz(r, 'max', sk[1]), -1000, 1000);
            if (smx <= smn) { smn = sk[0]; smx = sk[1]; }
            e.min = smn; e.max = smx;
            if (typ === 'segmente') {
                e.anzahl = klemme(ganz(r, 'anzahl', 12), 4, 40);
                e.richtung = liste2(r.richtung, E.RICHTUNGEN, 'waagrecht');
                e.luecke = klemme(ganz(r, 'luecke', 25), 0, 60);
                e.akzent = farbe2(r, 'akzent', '#B5F23D', warn);
                var sa2 = hexOder(r, 'akzent2', warn);
                if (sa2) e.akzent2 = sa2;
            } else {
                e.anzahl = klemme(ganz(r, 'anzahl', 7), 3, 12);
                e.richtung = liste2(r.richtung, E.RICHTUNGEN, 'senkrecht');
                e.akzent = farbe2(r, 'akzent', '#3DD66B', warn);
                e.akzent2 = farbe2(r, 'akzent2', '#FF4B3E', warn);
            }
        } else if (typ === 'symbol') {
            e.zeichen = liste2(r.zeichen, E.SYMBOLE, 'akku');
            e.form = liste2(r.form, E.SYMBOL_FORMEN, 'frei');
            e.rahmen = klemme(ganz(r, 'rahmen', 2), 0, 12);
            e.akzent = farbe2(r, 'akzent', '#35D0E6', warn);
        } else if (typ === 'text') {
            var wo = liste2(r.wort, E.WOERTER, '');
            if (!wo) return null;
            e.wort = wo;
            e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
            e.ausrichtung = liste2(r.ausrichtung, E.AUSRICHTUNGEN, 'links');
        } else if (typ === 'modus') {
            e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
            e.ausrichtung = liste2(r.ausrichtung, E.AUSRICHTUNGEN, 'mitte');
        } else if (typ === 'kamera') {
            e.rahmen = klemme(ganz(r, 'rahmen', 4), 0, E.KAMERA_MAX_RAHMEN);
            e.akzent = farbe2(r, 'akzent', '#35D0E6', warn);
        } else if (typ === 'zahl' || typ === 'gang' || typ === 'uhr') {
            e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
            e.ausrichtung = liste2(r.ausrichtung, E.AUSRICHTUNGEN, 'mitte');
        } else if (typ === 'navi' || typ === 'reifen' || typ === 'limit' || typ === 'blitzer' || typ === 'waechter') {
            e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
        } else if (typ === 'medien' || typ === 'verbrauch' || typ === 'naviinfo') {
            e.schrift = liste2(r.schrift, E.SCHRIFTEN_FREI, 'schmal');
            e.ausrichtung = liste2(r.ausrichtung, E.AUSRICHTUNGEN, 'mitte');
            if (typ === 'verbrauch') e.art = liste2(r.art, E.VERBRAUCH_ARTEN, 'beide');
        } else if (typ === 'karte') {
            e.blick = liste2(r.blick, E.KARTE_BLICKE, 'fahrt');
            e.rahmen = klemme(ganz(r, 'rahmen', 4), 0, E.KARTE_MAX_RAHMEN);
            e.akzent = farbe2(r, 'akzent', '#35D0E6', warn);
        } else if (typ === 'app') {
            e.paket = paketName(r.paket);
            e.rahmen = klemme(ganz(r, 'rahmen', 4), 0, E.APP_MAX_RAHMEN);
            e.akzent = farbe2(r, 'akzent', '#35D0E6', warn);
        } else if (typ === 'ring' || typ === 'linie') {
            e.dicke = klemme(ganz(r, 'dicke', 4), 1, 60);
        } else if (typ === 'flaeche') {
            e.ecken = klemme(ganz(r, 'ecken', 0), 0, 100);
            // v3: Rahmen um die Fläche (Kachel), nur wenn gesetzt
            var rd = ganz(r, 'rand', 0);
            if (rd > 0) { e.rand = klemme(rd, 1, 12); e.randfarbe = farbe2(r, 'randfarbe', '#35D0E6', warn); }
        } else if (typ === 'verlauf') {
            e.farbe2 = farbe2(r, 'farbe2', '#000000', warn);
            e.richtung = liste2(r.richtung, E.RICHTUNGEN, 'waagrecht');
        }
        stilPruefen(r, e);
        return e;
    }

    /** Farben hinter dem Mittelpunkt von Element i (oberste deckende Form, sonst Hintergrund; mit Bild beide Grenzen). */
    function dahinter(el, i, hg, mitBild) {
        var e = el[i], cx = e.x + e.b / 2, cy = e.y + e.h / 2;
        for (var j = i - 1; j >= 0; j--) {
            var f = el[j];
            if (f.typ !== 'flaeche' && f.typ !== 'verlauf' && f.typ !== 'karte') continue;
            if (cx < f.x || cx > f.x + f.b || cy < f.y || cy > f.y + f.h) continue;
            if (f.typ === 'karte') return karteSchleier(el, j, hg);
            if (f.typ === 'flaeche') return [f.farbe];
            return [mischeHex(f.farbe, f.farbe2, f.richtung === 'senkrecht' ? (cy - f.y) / f.h : (cx - f.x) / f.b)];
        }
        if (hg.form === 'kombi' && !imKombi(cx, cy)) return ['#000000'];   // außerhalb des Umrisses ist es schwarz
        var grund = hg.farbe;
        if (hg.art === 'verlauf') grund = mischeHex(hg.farbe, hg.farbe2, hg.richtung === 'waagrecht' ? cx / E.BREITE : cy / E.HOEHE);
        if (!mitBild) return [grund];
        return [mischeHex('#000000', grund, E.SCHLEIER), mischeHex('#FFFFFF', grund, E.SCHLEIER)];
    }
    /**
     * 0.1.43.9 (T3): Kartenbild im Kasten. Seit 0.1.43.16 liegt es nur unter dem schwächeren {@code SCHLEIER_KARTE};
     * dafür steht alles mit Information darauf (Route, Auto, Namensnennung, Elemente über der Karte) auf einer eigenen
     * Unterlage in der Farbe der Fläche dahinter. Geprüft wird gegen genau diese Unterlage.
     */
    function karteSchleier(el, i, hg) {
        return [karteUnterlage(el, i, hg)];
    }
    function karteUnterlage(el, i, hg) {
        return dahinter(el, i, hg, false)[0];
    }
    /** Index der Karte, auf der Element i liegt (oberste deckende Form unter seinem Mittelpunkt), sonst -1. */
    function karteUnter(el, i) {
        var e = el[i], cx = e.x + e.b / 2, cy = e.y + e.h / 2;
        for (var j = i - 1; j >= 0; j--) {
            var f = el[j];
            if (f.typ !== 'flaeche' && f.typ !== 'verlauf' && f.typ !== 'karte') continue;
            if (cx < f.x || cx > f.x + f.b || cy < f.y || cy > f.y + f.h) continue;
            return f.typ === 'karte' ? j : -1;
        }
        return -1;
    }
    function minKontrast(f, hinten) {
        var m = 21;
        for (var i = 0; i < hinten.length; i++) m = Math.min(m, kontrast(f, hinten[i]));
        return m;
    }

    /**
     * 0.1.43.31 Hintergrund-Vorlagen: gebündelte Bilder als data-URL je Name (hintergrundBilder setzt sie, z. B. nach dem
     * Laden mit PanoptesTachoHintergruende.laden). Ohne Bild bleibt eine Vorlage unbekannt und fällt still weg.
     */
    var HG_BILDER = {}, HG_VORLAGE_RE = /^[a-z0-9-]{2,30}$/;
    function hgVorlage(v) { return typeof v === 'string' && HG_VORLAGE_RE.test(v) && E.HG_VORLAGEN.indexOf(v) >= 0 ? v : null; }
    function hintergrundBilder(m) {
        for (var k in m) if (Object.prototype.hasOwnProperty.call(m, k) && hgVorlage(k) && typeof m[k] === 'string') HG_BILDER[k] = m[k];
    }

    /**
     * Prüft ein Design der Version 2. Ergebnis wie pruefeEigen: { eigen, warnungen }.
     * 0.1.43.31: vorlagenBild (optional) = Bild der genannten Hintergrund-Vorlage, sonst aus hintergrundBilder. Regeln wie
     * TachoFrei: eigenes Bild gewinnt; sonst kommt das Vorlagen-Bild VOR der Prüfung als bild hinein; fällt das Bild weg
     * (ungültig, bild_kontrast), fällt auch die Vorlage weg; die Version ändert sich nicht.
     */
    function pruefeFrei(roh, vorlagenBild) {
        var warn = [], i;
        var rh = roh.hintergrund && typeof roh.hintergrund === 'object' ? roh.hintergrund : null;
        var hg = {
            art: liste2(rh ? rh.art : '', E.HG_ARTEN, 'farbe'),
            farbe: farbe2(rh, 'farbe', '#0E1620', warn),
            farbe2: farbe2(rh, 'farbe2', '#05090D', warn),
            richtung: liste2(rh ? rh.richtung : '', E.RICHTUNGEN, 'senkrecht')
        };
        if (liste2(rh ? rh.form : '', E.HG_FORMEN, 'rechteck') === 'kombi') hg.form = 'kombi';
        var bild = null, rb = roh.bild, vorlage = hgVorlage(rh ? rh.vorlage : null);
        if (vorlage && !(typeof rb === 'string' && rb.length > 0)) {
            var vb = typeof vorlagenBild === 'string' && vorlagenBild ? vorlagenBild : HG_BILDER[vorlage];
            if (typeof vb === 'string' && vb) rb = vb; else vorlage = null;
        }
        if (typeof rb === 'string' && rb.length > 0) { if (bildOk(rb)) bild = rb; else warn.push('bild_ungueltig'); }
        var re = Object.prototype.toString.call(roh.elemente) === '[object Array]' ? roh.elemente : [], el = [];
        if (re.length > E.MAX_ELEMENTE) warn.push('zu_viele');
        for (i = 0; i < re.length && el.length < E.MAX_ELEMENTE; i++) {
            var e = elementPruefen(re[i], warn);
            if (e) el.push(e);
        }
        var tempo = -1;
        for (i = 0; i < el.length; i++) {
            if (!istTempo(el[i])) continue;
            if (tempo < 0) { tempo = i; continue; }
            el.splice(i--, 1);
            if (warn.indexOf('tempo_einmal') < 0) warn.push('tempo_einmal');
        }
        if (tempo < 0) {
            el.push({ typ: 'zahl', wert: 'tempo', x: 700, y: 150, b: 260, h: 150, farbe: '#FFFFFF', schrift: 'schmal', ausrichtung: 'mitte' });
            warn.push('tempo_pflicht');
        } else {
            var t = el[tempo];
            if (t.h < E.TEMPO_MIN_HOEHE || t.b < E.TEMPO_MIN_BREITE) {
                var nb = Math.max(t.b, E.TEMPO_MIN_BREITE), nh = Math.max(t.h, E.TEMPO_MIN_HOEHE);
                var cx = t.x + Math.floor(t.b / 2), cy = t.y + Math.floor(t.h / 2);
                t.b = nb; t.h = nh;
                t.x = klemme(cx - Math.floor(nb / 2), 0, E.BREITE - nb);
                t.y = klemme(cy - Math.floor(nh / 2), 0, E.HOEHE - nh);
                warn.push('tempo_groesse');
            }
        }
        // Karte (T1): höchstens eine, mindestens KARTE_MIN_BREITE × KARTE_MIN_HOEHE
        var karte = -1;
        for (i = 0; i < el.length; i++) {
            if (el[i].typ !== 'karte') continue;
            if (karte < 0) { karte = i; continue; }
            el.splice(i--, 1);
            if (warn.indexOf('karte_einmal') < 0) warn.push('karte_einmal');
        }
        if (karte >= 0) {
            var k = el[karte];
            if (k.b < E.KARTE_MIN_BREITE || k.h < E.KARTE_MIN_HOEHE) {
                var kb = Math.max(k.b, E.KARTE_MIN_BREITE), kh = Math.max(k.h, E.KARTE_MIN_HOEHE);
                var kx = k.x + Math.floor(k.b / 2), ky = k.y + Math.floor(k.h / 2);
                k.b = kb; k.h = kh;
                k.x = klemme(kx - Math.floor(kb / 2), 0, E.BREITE - kb);
                k.y = klemme(ky - Math.floor(kh / 2), 0, E.HOEHE - kh);
                warn.push('karte_groesse');
            }
        }
        appPruefen(el, warn);
        kameraPruefen(el, warn);
        var nText = 0;
        for (i = 0; i < el.length; i++) {
            if (el[i].typ !== 'text') continue;
            if (++nText <= E.MAX_TEXT) continue;
            el.splice(i--, 1);
            if (warn.indexOf('text_zu_viele') < 0) warn.push('text_zu_viele');
        }
        var kw = false;
        for (var runde = 0; runde < 2; runde++) {
            var weg = false;
            for (i = 0; i < el.length; i++) {
                var x = el[i];
                if (!infoTyp(x.typ)) continue;
                var hinten = x.typ === 'karte' ? karteSchleier(el, i, hg) : dahinter(el, i, hg, bild !== null);
                var felder = infoFelder(x);
                for (var fi = 0; fi < felder.length; fi++) {
                    var feld = felder[fi];
                    if (minKontrast(x[feld], hinten) >= E.MIN_KONTRAST) continue;
                    var best = minKontrast('#FFFFFF', hinten) >= minKontrast('#000000', hinten) ? '#FFFFFF' : '#000000';
                    if (minKontrast(best, hinten) < E.MIN_KONTRAST) { weg = true; break; }
                    x[feld] = best;
                    kw = true;
                }
                if (weg) break;
            }
            if (!weg) break;
            bild = null;
            warn.push('bild_kontrast');
        }
        if (kw) warn.push('kontrast');
        var o = { format: E.FORMAT, version: istV3(el) || hg.form ? E.VERSION_V3 : E.VERSION_FREI, basis: liste2(roh.basis, DESIGNS, 'klar'), hintergrund: hg };
        if (bild) o.bild = bild;
        if (vorlage && bild) hg.vorlage = vorlage;
        o.elemente = el;
        return { eigen: o, warnungen: warn };
    }

    /** Leerer Start: nur die Pflicht-Geschwindigkeit. */
    function leerFrei() {
        return pruefeFrei({ hintergrund: { art: 'farbe', farbe: '#0E1620' }, elemente: [
            { typ: 'zahl', wert: 'tempo', x: 370, y: 150, b: 260, h: 150, farbe: '#FFFFFF' }] }).eigen;
    }

    /**
     * Version 1 (feste Plätze) oder ein Galerie-Design in Elemente zerlegen. Ergebnis { eigen, zerlegt }:
     * zerlegt = false, wenn das Design eine eigene Zeichnung hat, die sich nicht zerlegen lässt (ehrlicher Hinweis).
     */
    function zuElementen(v1, dsg) {
        // 0.1.43.30: Tacho-Vorlagen sind schon Designs der Version 2 und werden vollständig übernommen.
        if (EXTRA[dsg] && EXTRA[dsg].frei) {
            var gv = pruefeFrei(JSON.parse(JSON.stringify(EXTRA[dsg].frei)));
            return { eigen: gv.eigen, zerlegt: true, warnungen: gv.warnungen };
        }
        var f = v1.farben, p = v1.plaetze, el = [], i;
        var zeiger = v1.zeiger === 'nadel' ? 'nadel' : 'ring';
        var gross = { links: [35, 103, 270, 270], mitte: [335, 103, 330, 270], rechts: [695, 103, 270, 270] };
        var klein = { oben_links: [18, 14, 300, 'links'], oben_mitte: [350, 14, 300, 'mitte'], oben_rechts: [682, 14, 300, 'rechts'],
            unten_links: [18, 396, 300, 'links'], unten_mitte: [350, 396, 300, 'mitte'], unten_rechts: [682, 396, 300, 'rechts'] };
        var th = THEMEN[dsg] || null;
        var hg = th && dsg !== EIGEN ? { art: 'verlauf', farbe: th.bg0, farbe2: th.bg1, richtung: 'senkrecht' }
            : { art: 'farbe', farbe: f.hintergrund, farbe2: f.hintergrund, richtung: 'senkrecht' };
        for (i = 0; i < E.GROSS.length; i++) {
            var g = gross[E.GROSS[i]], a = p[E.GROSS[i]];
            var basis = { x: g[0], y: g[1], b: g[2], h: g[3], farbe: f.ziffern, akzent: f.zeiger, schrift: v1.schrift };
            if (a === 'leer' || !a) continue;
            if (a === 'navi' || a === 'gang' || a === 'uhr') { basis.typ = a; el.push(basis); continue; }
            if (E.RUND_WERTE.indexOf(a) >= 0 && v1.zeiger !== 'zahl') { basis.typ = 'rund'; basis.wert = a; basis.form = zeiger; el.push(basis); continue; }
            basis.typ = 'zahl'; basis.wert = a === 'leistung' ? 'leistung' : a; basis.y = g[1] + 75; basis.h = 120;
            el.push(basis);
        }
        for (var k in klein) if (klein.hasOwnProperty(k)) {
            var q = klein[k], b = p[k];
            if (!b || b === 'leer') continue;
            var z = { x: q[0], y: q[1], b: q[2], h: 40, farbe: b === 'gang' || b === 'uhr' ? f.ziffern : f.ziffern, schrift: v1.schrift, ausrichtung: q[3] };
            if (b === 'gang' || b === 'uhr') z.typ = b; else { z.typ = 'zahl'; z.wert = b; }
            el.push(z);
        }
        var g2 = pruefeFrei({ basis: dsg || v1.basis, hintergrund: hg, elemente: el });
        var eigeneZeichnung = !!EXTRA[dsg] || dsg === 'horizont' || dsg === 'route';
        return { eigen: g2.eigen, zerlegt: !eigeneZeichnung, warnungen: g2.warnungen };
    }

    // ---- Zeichnen (Version 2)
    var BILDER = {}, bildGeladen = false;
    // 0.1.43.9 (T3): letztes Kartenbild des Kerns (kommt nur bei Änderung mit)
    var karteSrc = null;
    function bildVon(s) {
        if (BILDER[s]) return BILDER[s];
        var keys = Object.keys(BILDER);
        if (keys.length > 2) BILDER = {};   // höchstens wenige Bilder im Speicher
        var im = new Image();
        im.onload = function () { bildGeladen = true; };
        im.src = s;
        BILDER[s] = im;
        return im;
    }

    function schriftFam(s) { return FAMILIEN[s] || COND; }

    function wertVon(w, d) {
        switch (w) {
            case 'tempo': return { v: zahl(d.kmh) ? d.kmh : null, t: zahl(d.kmh) ? String(Math.round(d.kmh)) : '–', e: 'km/h' };
            case 'leistung': return { v: zahl(d.kw) ? d.kw : null, t: zahl(d.kw) ? (d.kw < -0.5 ? '−' : '') + Math.abs(Math.round(d.kw)) : '–', e: 'kW' };
            case 'akku': return { v: zahl(d.soc) ? d.soc : null, t: zahl(d.soc) ? String(Math.round(d.soc)) : '–', e: '%' };
            case 'reichweite': return { v: zahl(d.reichweiteKm) ? d.reichweiteKm : null, t: zahl(d.reichweiteKm) ? String(Math.round(d.reichweiteKm)) : '–', e: 'km' };
            case 'aussen': return { v: null, t: zahl(d.aussenC) ? Math.round(d.aussenC) + '°' : '–', e: 'C' };
            case 'kmstand': return { v: null, t: zahl(d.kmStand) ? tausender(d.kmStand) : '–', e: 'km' };
            case 'akkutemp': return { v: zahl(d.akkuTempC) ? d.akkuTempC : null, t: zahl(d.akkuTempC) ? Math.round(d.akkuTempC) + '°' : '–', e: 'C' };
            default: return { v: null, t: '–', e: '' };
        }
    }

    /** Text so groß wie möglich in die Box (Höhe px, schrumpft auf die Breite). */
    function textBox(c, s, e, x, y, b, h, farbe, fam, aus) {
        var px = h * 0.78, pe = e ? px * 0.34 : 0;
        c.font = '700 ' + Math.round(px) + 'px ' + fam;
        var bw = c.measureText(s).width;
        c.font = '600 ' + Math.max(1, Math.round(pe)) + 'px ' + fam;
        var ew = e ? c.measureText(' ' + e).width : 0;
        var k = (bw + ew) > b ? b / (bw + ew) : 1;
        px *= k; pe *= k; bw *= k; ew *= k;
        var x0 = aus === 'links' ? x : aus === 'rechts' ? x + b - bw - ew : x + (b - bw - ew) / 2, cy = y + h / 2;
        text(c, s, x0, cy, px, farbe, { ausrichtung: 'left', gewicht: '700', familie: fam });
        if (e) text(c, ' ' + e, x0 + bw, cy + px * 0.22, pe, farbe, { ausrichtung: 'left', gewicht: '600', familie: fam });
    }

    function instrument(c, e, d) {
        var cx = e.x + e.b / 2, cy = e.y + e.h / 2, r = Math.min(e.b, e.h) / 2 * 0.9, w = wertVon(e.wert, d);
        var von = Math.PI * 0.75 + e.drehung * Math.PI / 180, spanne = Math.PI * 1.5, sp = e.max - e.min;
        var n0 = clamp((0 - e.min) / sp, 0, 1), a = w.v === null ? null : clamp((w.v - e.min) / sp, 0, 1);
        var fam = schriftFam(e.schrift);
        c.save();
        c.lineCap = 'round';
        c.globalAlpha = 0.25;
        c.strokeStyle = e.farbe;
        c.lineWidth = r * 0.08;
        c.beginPath();
        c.arc(cx, cy, r, von, von + spanne);
        c.stroke();
        if (e.stil === 'metall') luenetteMetall(c, cx, cy, r);
        if (e.striche === 'fein') feineStriche(c, e, cx, cy, r, von, spanne);
        c.globalAlpha = 0.6;
        c.lineWidth = Math.max(1, r * 0.018);
        for (var i = 0; i <= 10; i++) {
            var wi = von + spanne * i / 10, r2 = r - r * (i % 2 === 0 ? 0.16 : 0.1);
            c.beginPath();
            c.moveTo(cx + Math.cos(wi) * (r - r * 0.06), cy + Math.sin(wi) * (r - r * 0.06));
            c.lineTo(cx + Math.cos(wi) * r2, cy + Math.sin(wi) * r2);
            c.stroke();
        }
        c.globalAlpha = 1;
        if (e.zone !== undefined && e.zone < e.max) {
            // v3: ruhige Farbzone ab einem Wert (z. B. rot ab 130 km/h), außen am Bogen
            var z0 = von + spanne * clamp((e.zone - e.min) / sp, 0, 1);
            c.strokeStyle = e.zonenfarbe; c.lineCap = 'butt'; c.lineWidth = r * 0.05;
            c.beginPath(); c.arc(cx, cy, r * 1.04, z0, von + spanne); c.stroke();
            c.lineCap = 'round';
        }
        if (e.zahlen) {
            for (var zi = 0; zi <= 10; zi += 2) {
                var zw = von + spanne * zi / 10, zr = r * 0.7, zv = e.min + sp * zi / 10;
                text(c, String(Math.round(zv)), cx + Math.cos(zw) * zr, cy + Math.sin(zw) * zr, r * 0.12,
                    e.zone !== undefined && zv >= e.zone ? e.zonenfarbe : e.farbe, { gewicht: '700', familie: fam });
            }
        }
        if (a !== null) {
            var wa = von + spanne * n0, wb = von + spanne * a;
            c.strokeStyle = e.akzent;
            c.fillStyle = e.akzent;
            if (e.form === 'nadel') {
                c.lineWidth = Math.max(2, r * 0.05);
                c.beginPath();
                c.moveTo(cx - Math.cos(wb) * r * 0.1, cy - Math.sin(wb) * r * 0.1);
                c.lineTo(cx + Math.cos(wb) * r * 0.88, cy + Math.sin(wb) * r * 0.88);
                c.stroke();
                c.beginPath();
                c.arc(cx, cy, r * 0.07, 0, TAU);
                c.fill();
            } else if (Math.abs(wb - wa) > 0.002) {
                var lo = Math.min(wa, wb), hi = Math.max(wa, wb);
                if (e.form === 'balken') {
                    c.lineCap = 'butt';
                    c.lineWidth = r * 0.12;
                    var seg = 30, schritt = spanne / seg;
                    for (var s = 0; s < seg; s++) {
                        var sa = von + schritt * s, sb = sa + schritt * 0.7;
                        if (sb < lo - 0.001 || sa > hi + 0.001) continue;
                        c.beginPath();
                        c.arc(cx, cy, r, Math.max(sa, lo), Math.min(sb, hi));
                        c.stroke();
                    }
                } else if (e.akzent2) {
                    // v3: Verlauf über den Bogen in kleinen Stücken (ohne Kegelverlauf, läuft auch in alten WebViews)
                    c.lineWidth = r * 0.1; c.lineCap = 'butt';
                    var stueck = 48;
                    for (var st = 0; st < stueck; st++) {
                        var s0 = von + spanne * st / stueck, s1 = von + spanne * (st + 1) / stueck;
                        if (s1 < lo || s0 > hi) continue;
                        c.strokeStyle = mischeHex(e.akzent, e.akzent2, st / (stueck - 1));
                        c.beginPath(); c.arc(cx, cy, r, Math.max(s0, lo), Math.min(s1 + 0.004, hi)); c.stroke();
                    }
                } else {
                    c.lineWidth = r * 0.1;
                    c.beginPath();
                    c.arc(cx, cy, r, lo, hi);
                    c.stroke();
                }
            }
        }
        c.restore();
        var unten = e.form === 'nadel';
        text(c, w.t, cx, unten ? cy + r * 0.45 : cy - r * 0.04, r * (unten ? 0.4 : w.t.length > 4 ? 0.42 : 0.62), e.farbe, { gewicht: '700', familie: fam });
        text(c, w.e, cx, unten ? cy + r * 0.75 : cy + r * 0.45, r * 0.18, e.farbe, { gewicht: '600', familie: fam });
    }

    function balkenZeichnen(c, e, d) {
        var w = wertVon(e.wert, d), sp = e.max - e.min, n0 = clamp((0 - e.min) / sp, 0, 1);
        c.save();
        c.globalAlpha = 0.25;
        c.fillStyle = e.farbe;
        c.fillRect(e.x, e.y, e.b, e.h);
        c.globalAlpha = 1;
        if (w.v !== null) {
            var a = clamp((w.v - e.min) / sp, 0, 1), lo = Math.min(n0, a), hi = Math.max(n0, a);
            c.fillStyle = e.akzent;
            if (e.richtung === 'senkrecht') c.fillRect(e.x, e.y + e.h * (1 - hi), e.b, e.h * (hi - lo));
            else c.fillRect(e.x + e.b * lo, e.y, e.b * (hi - lo), e.h);
        }
        c.restore();
    }

    function hgFuellen(c, x, y, b, h, hg) {
        if (hg.art === 'verlauf') {
            var g = hg.richtung === 'waagrecht' ? c.createLinearGradient(x, 0, x + b, 0) : c.createLinearGradient(0, y, 0, y + h);
            g.addColorStop(0, hg.farbe);
            g.addColorStop(1, hg.farbe2);
            c.fillStyle = g;
        } else {
            c.fillStyle = hg.farbe;
        }
        c.fillRect(x, y, b, h);
    }

    /**
     * Karte (T1): Rahmen, darin die Route der Panoptes-Navigation (Skizze voraus, Meter relativ zum Auto) und das Auto.
     * Ohne gewählte Kartenquelle nur Rahmen und Kartenzeichen; ohne Route nur der Rahmen. Keine Wörter, keine Position.
     */
    function karteZeichnen(c, e, d) {
        var x = e.x, y = e.y, b = e.b, h = e.h, rr = Math.min(b, h) * 0.08, my = y + h / 2;
        c.save();
        if (e.rahmen > 0) {
            c.strokeStyle = e.akzent; c.lineWidth = e.rahmen;
            rund(c, x + e.rahmen / 2, y + e.rahmen / 2, b - e.rahmen, h - e.rahmen, rr); c.stroke();
        }
        rund(c, x + e.rahmen, y + e.rahmen, b - 2 * e.rahmen, h - 2 * e.rahmen, Math.max(0, rr - e.rahmen));
        c.clip();
        var q = d.karteQuelle, n = d.navi, cx = x + b / 2, g = Math.min(b, h);
        var kb = d.karteBild, im = kb && kb.src && (q === 'community' || q === 'osm') ? bildVon(kb.src) : null;
        var mitBild = !!(im && im.complete && im.naturalWidth && kb.mpp > 0 && kb.b > 0);
        if (q !== 'community' && q !== 'osm') {
            // Kartenzeichen (gefaltete Karte), gedämpft: keine Quelle gewählt, nichts geht ins Netz
            var s = g * 0.16;
            c.globalAlpha = 0.45; c.strokeStyle = e.farbe; c.lineWidth = Math.max(2, s * 0.12); c.lineJoin = 'round';
            c.beginPath();
            c.moveTo(cx - 1.5 * s, my - s); c.lineTo(cx - 0.5 * s, my - 1.3 * s); c.lineTo(cx + 0.5 * s, my - s);
            c.lineTo(cx + 1.5 * s, my - 1.3 * s); c.lineTo(cx + 1.5 * s, my + 1.3 * s); c.lineTo(cx + 0.5 * s, my + s);
            c.lineTo(cx - 0.5 * s, my + 1.3 * s); c.lineTo(cx - 1.5 * s, my + s); c.closePath();
            c.moveTo(cx - 0.5 * s, my - 1.3 * s); c.lineTo(cx - 0.5 * s, my + 1.3 * s);
            c.moveTo(cx + 0.5 * s, my - s); c.lineTo(cx + 0.5 * s, my + s);
            c.stroke(); c.restore();
            return;
        }
        var unterlage = e.schleier || '#000000';
        if (mitBild) {
            // Kartenbild vom Kern (netzfrei übergeben), darüber der schwächere Kartenschleier der Fläche dahinter
            c.drawImage(im, x, y, b, h);
            c.globalAlpha = E.SCHLEIER_KARTE; c.fillStyle = unterlage; c.fillRect(x, y, b, h);
            c.globalAlpha = 1;
        }
        if (!n && !mitBild) { c.restore(); return; }
        var kurs = n && typeof n.kurs === 'number' ? n.kurs : mitBild && typeof kb.kurs === 'number' ? kb.kurs : null;
        var p = n ? n.skizze || [] : [], nord = e.blick === 'nord' && kurs !== null;
        var ay = e.blick === 'nord' ? my : y + h * 0.72, w = 0, i;
        for (i = 0; i + 1 < p.length; i += 2) w = Math.max(w, Math.abs(p[i]), Math.abs(p[i + 1]));
        var k = mitBild ? (b / kb.b) / kb.mpp : g * (nord ? 0.42 : 0.6) / Math.max(150, w), rad = nord ? kurs * Math.PI / 180 : 0;
        var co = Math.cos(rad), si = Math.sin(rad);
        var lw = Math.max(3, g * 0.035), rand = Math.max(2, lw * 0.6);
        if (p.length >= 4) {
            c.lineCap = 'round'; c.lineJoin = 'round';
            c.beginPath(); c.moveTo(cx, ay);
            for (i = 0; i + 1 < p.length; i += 2) {
                // Skizze ist fahrtrichtungsoben; nordoben um den Kurs zurückdrehen
                var sx = nord ? p[i] * co + p[i + 1] * si : p[i], sy = nord ? -p[i] * si + p[i + 1] * co : p[i + 1];
                c.lineTo(cx + sx * k, ay - sy * k);
            }
            // 0.1.43.16: erst die Unterlage (breiter, Farbe der Fläche dahinter), dann die Route darauf
            c.strokeStyle = unterlage; c.lineWidth = lw + 2 * rand; c.stroke();
            c.strokeStyle = e.farbe; c.lineWidth = lw; c.stroke();
        }
        // Auto als Pfeil; fahrtrichtungsoben zeigt er nach oben (mit Unterlage als Rand)
        var a = g * 0.07;
        c.translate(cx, ay); c.rotate(rad);
        c.beginPath();
        c.moveTo(0, -a * 1.3); c.lineTo(a, a); c.lineTo(0, a * 0.45); c.lineTo(-a, a); c.closePath();
        c.lineJoin = 'round'; c.strokeStyle = unterlage; c.lineWidth = 2 * rand; c.stroke();
        c.fillStyle = e.farbe; c.fill();
        c.restore();
        if (mitBild && kb.nennung) {
            // Namensnennung der Kartenquelle (Lizenz), klein unten rechts im Kasten, auf eigener Unterlage
            c.save();
            var ng = Math.max(9, h * 0.05), nt = String(kb.nennung).slice(0, 60);
            c.font = '500 ' + Math.round(ng) + 'px ' + SANS;
            var nb = c.measureText(nt).width + 8, nx = x + b - e.rahmen - nb, ny = y + h - e.rahmen - ng * 1.35;
            c.fillStyle = unterlage; c.fillRect(nx, ny, nb, ng * 1.35);
            text(c, nt, x + b - e.rahmen - 4, y + h - e.rahmen - Math.max(6, h * 0.035), ng,
                e.farbe, { ausrichtung: 'right', familie: SANS, gewicht: '500' });
            c.restore();
        }
    }

    /**
     * 0.1.43.9 (T2) App-Fenster: nur Rahmen und ein App-Zeichen (vier Kacheln), keine Wörter. Am Fahrerdisplay legt der
     * Kern das echte Fenster der gewählten App genau darüber; geht das nicht, bleibt der Rahmen leer.
     */
    function appZeichnen(c, e) {
        var x = e.x, y = e.y, b = e.b, h = e.h, rr = Math.min(b, h) * 0.06, r = e.rahmen || 0;
        c.save();
        if (r > 0) {
            c.strokeStyle = e.akzent; c.lineWidth = r;
            rund(c, x + r / 2, y + r / 2, b - r, h - r, rr); c.stroke();
        }
        var g = Math.min(b, h) * 0.12, cx = x + b / 2, cy = y + h / 2, l = g * 0.42;
        c.globalAlpha = 0.45; c.fillStyle = e.farbe;
        for (var i = 0; i < 4; i++) {
            rund(c, cx + (i % 2 ? l * 0.2 : -l * 1.2), cy + (i < 2 ? -l * 1.2 : l * 0.2), l, l, l * 0.2);
            c.fill();
        }
        c.restore();
    }


    // ------------------------------------------------------------ 0.1.43.28 neue Werte und Warnhervorhebung

    /**
     * Wörter im Bild (0.1.43.30): Der Renderer hat keine festen Texte mehr. Sie stehen in den Sprachdateien
     * (web/i18n/<sprache>.json, Abschnitt "tacho_bild") und kommen so herein:
     *   - Tacho-Ansicht (App, Fahrerdisplay/Mittelbildschirm): die App setzt Sprache und Wörter mit PanoptesTacho.sprache();
     *   - Web-Oberfläche (Vorschau, Galerie): über BYD.i18n der Seite;
     *   - Browser-Vorschau tacho-ansicht.html: die einbettende Seite ruft tachoSprache(sprache, wörter).
     * Ohne Wörter bleibt die Beschriftung leer – nie eine fremde Sprache. Nur Beschriftung, keine Werte.
     */
    var SPRACHE = { lang: '', worte: null };
    function sprache(lang, worte) {
        SPRACHE.lang = String(lang || '').slice(0, 2).toLowerCase();
        SPRACHE.worte = worte && typeof worte === 'object' ? worte : null;
        return SPRACHE.lang;
    }
    function i18n() { return window.BYD && window.BYD.i18n && typeof window.BYD.i18n.t === 'function' ? window.BYD.i18n : null; }
    function wort(k) {
        if (SPRACHE.worte) { var v = SPRACHE.worte[k]; return typeof v === 'string' ? v : ''; }
        var i = i18n();
        if (i) { var s = i.t('tacho_bild.' + k); if (typeof s === 'string' && s !== 'tacho_bild.' + k) return s; }
        return '';
    }
    function spracheJetzt() {
        if (SPRACHE.lang) return SPRACHE.lang;
        var i = i18n();
        if (i && typeof i.getLang === 'function' && i.getLang()) return String(i.getLang()).slice(0, 2).toLowerCase();
        return String((typeof navigator !== 'undefined' && navigator.language) || 'de').slice(0, 2).toLowerCase();
    }
    function komma(v) {
        var s = (Math.round(v * 10) / 10).toFixed(1);
        return spracheJetzt() === 'en' ? s : s.replace('.', ',');
    }

    /** Warnfarbe mit dem besseren Kontrast zur Fläche dahinter (hell bernstein oder dunkel braun). Nie blinkend. */
    var WARN_HELL = '#FFB300', WARN_DUNKEL = '#7A3B00';
    function warnFarbe(hinten) { return minKontrast(WARN_HELL, hinten) >= minKontrast(WARN_DUNKEL, hinten) ? WARN_HELL : WARN_DUNKEL; }

    /** Warnt das Element gerade? (Kern liefert d.warn mit 10 s Hysterese.) */
    function warntElement(e, d) {
        var w = d.warn;
        if (!w) return false;
        if (e.typ === 'reifen') return !!w.reifen;
        if (e.typ === 'limit') return !!w.tempo;
        if (e.wert === 'tempo') return !!w.tempo;
        if (e.wert === 'akku') return !!w.akku;
        return false;
    }

    /** Ruhiges Warnzeichen (Dreieck mit Ausrufezeichen) oben rechts am Element. */
    function warnZeichen(c, e, farbe, grund) {
        var g = clamp(Math.min(e.b, e.h) * 0.2, 18, 56), x = e.x + e.b - g * 1.05, y = e.y + g * 0.08;
        c.save();
        c.beginPath();
        c.moveTo(x + g / 2, y); c.lineTo(x + g, y + g * 0.9); c.lineTo(x, y + g * 0.9); c.closePath();
        c.fillStyle = farbe; c.fill();
        c.restore();
        text(c, '!', x + g / 2, y + g * 0.56, g * 0.62, grund, { gewicht: '700', familie: SANS });
    }

    /** Text auf eine Breite kürzen (mit …). */
    function passend(c, s, b) {
        if (c.measureText(s).width <= b) return s;
        var t = s;
        while (t.length > 1 && c.measureText(t + '…').width > b) t = t.slice(0, -1);
        return t + '…';
    }

    function reifenZeichnen(c, e, d, warn, wf) {
        if (e.form === 'auto') { reifenAuto(c, e, d, warn, wf); return; }
        var r = d.reifen, w = d.warn || {}, fam = schriftFam(e.schrift);
        var bx = e.x + e.b * 0.36, bw = e.b * 0.28, by = e.y + e.h * 0.14, bh = e.h * 0.72;
        c.save();
        c.globalAlpha = 0.35; c.strokeStyle = e.farbe; c.lineWidth = Math.max(2, e.b * 0.012);
        rund(c, bx, by, bw, bh, bw * 0.3); c.stroke();
        c.restore();
        var px = Math.min(e.h * 0.15, e.b * 0.13);
        text(c, 'bar', e.x + e.b / 2, e.y + e.h * 0.07, px * 0.5, e.farbe, { gewicht: '600', familie: fam });
        var pos = [[0.17, 0.3], [0.83, 0.3], [0.17, 0.74], [0.83, 0.74]];
        for (var i = 0; i < 4; i++) {
            var v = r && zahl(r[i]) ? r[i] : null;
            var tief = warn && w.raeder && w.raeder[i];
            var f = tief ? wf : e.farbe;
            text(c, v === null ? '–' : komma(v), e.x + e.b * pos[i][0], e.y + e.h * pos[i][1], px, f, { gewicht: '700', familie: fam });
            // Rad als kleiner Balken an der Draufsicht
            c.save(); c.globalAlpha = tief ? 1 : 0.5; c.fillStyle = f;
            c.fillRect(i % 2 === 0 ? bx - bw * 0.14 : bx + bw * 1.0, by + (i < 2 ? bh * 0.12 : bh * 0.68), bw * 0.14, bh * 0.2);
            c.restore();
        }
    }

    function verbrauchZeichnen(c, e, d) {
        var v = d.verbrauch || {}, fam = schriftFam(e.schrift);
        var fahrt = zahl(v.fahrt) ? v.fahrt : null, gl = zahl(v.gleitend) ? v.gleitend : null, au = zahl(v.auto) ? v.auto : null;
        var haupt, hauptWort, neben = null, nebenWort = '';
        if (e.art === 'fahrt') { haupt = fahrt; hauptWort = wort('fahrt'); }
        else if (e.art === 'gleitend') { haupt = gl !== null ? gl : au; hauptWort = wort(gl !== null ? 'gleitend' : 'auto'); }
        else {
            haupt = fahrt; hauptWort = wort('fahrt');
            neben = gl !== null ? gl : au; nebenWort = wort(gl !== null ? 'gleitend' : 'auto');
            if (haupt === null && neben !== null) { haupt = neben; hauptWort = nebenWort; neben = null; }
        }
        var obenH = e.art === 'beide' ? e.h * 0.62 : e.h * 0.8;
        text(c, hauptWort, e.x + e.b / 2, e.y + e.h * 0.08, Math.min(e.h * 0.1, e.b * 0.09), e.farbe, { gewicht: '600', familie: fam });
        textBox(c, haupt === null ? '–' : komma(haupt), 'kWh/100 km', e.x, e.y + e.h * 0.14, e.b, obenH * 0.8, e.farbe, fam, e.ausrichtung);
        if (e.art === 'beide') {
            text(c, nebenWort + '  ' + (neben === null ? '–' : komma(neben)), e.x + e.b / 2, e.y + e.h * 0.86,
                Math.min(e.h * 0.12, e.b * 0.1), e.farbe, { gewicht: '600', familie: fam });
        }
    }

    function limitZeichnen(c, e, d, warn, wf) {
        var cx = e.x + e.b / 2, cy = e.y + e.h / 2, r = Math.min(e.b, e.h) / 2 * 0.92, fam = schriftFam(e.schrift);
        if (!zahl(d.limit)) {
            // Ohne belegtes Limit: nur ein leiser Rahmen, nichts vortäuschen.
            c.save(); c.globalAlpha = 0.3; c.strokeStyle = e.farbe; c.lineWidth = r * 0.14;
            c.beginPath(); c.arc(cx, cy, r * 0.93, 0, TAU); c.stroke(); c.restore();
            text(c, '–', cx, cy, r * 0.7, e.farbe, { gewicht: '700', familie: fam });
            return;
        }
        c.save();
        c.beginPath(); c.arc(cx, cy, r, 0, TAU); c.fillStyle = '#FFFFFF'; c.fill();
        c.lineWidth = r * 0.17; c.strokeStyle = '#C8102E';
        c.beginPath(); c.arc(cx, cy, r * 0.915, 0, TAU); c.stroke();
        if (warn) { c.lineWidth = r * 0.06; c.strokeStyle = wf; c.beginPath(); c.arc(cx, cy, r * 1.0, 0, TAU); c.stroke(); }
        c.restore();
        var s = String(Math.round(d.limit));
        text(c, s, cx, cy + r * 0.04, r * (s.length > 2 ? 0.72 : 0.92), '#000000', { gewicht: '700', familie: fam });
    }

    function medienZeichnen(c, e, d) {
        var m = d.medien, fam = schriftFam(e.schrift), aus = e.ausrichtung;
        var x = aus === 'links' ? e.x : aus === 'rechts' ? e.x + e.b : e.x + e.b / 2, al = aus === 'links' ? 'left' : aus === 'rechts' ? 'right' : 'center';
        var px = Math.min(e.h * 0.3, e.b * 0.12);
        if (!m || !m.titel) {
            c.save(); c.globalAlpha = 0.6;
            text(c, '♪  ' + wort('medien'), x, e.y + e.h / 2, px * 0.7, e.farbe, { ausrichtung: al, gewicht: '600', familie: fam });
            c.restore();
            return;
        }
        c.font = '700 ' + Math.round(px) + 'px ' + fam;
        var t = passend(c, '♪ ' + m.titel, e.b);
        text(c, t, x, e.y + e.h * (m.interpret ? 0.34 : 0.5), px, e.farbe, { ausrichtung: al, gewicht: '700', familie: fam });
        if (m.interpret) {
            c.font = '500 ' + Math.round(px * 0.8) + 'px ' + fam;
            var i = passend(c, m.interpret, e.b);
            text(c, i, x, e.y + e.h * 0.72, px * 0.8, e.farbe, { ausrichtung: al, gewicht: '500', familie: fam });
        }
    }

    // ------------------------------------------------------------ 0.1.43.30 Navi im Tacho

    /** Quelle des Hinweises als kurzer Name (nur Maps/Waze; Panoptes-eigene Navigation braucht keinen). */
    function naviQuelle(n) { return n && n.quelle === 'waze' ? 'Waze' : n && n.quelle === 'maps' ? 'Google Maps' : ''; }

    /**
     * Element „Navi“: Pfeil links, rechts Entfernung, Straßenname und Quelle (Panoptes-Navigation oder Google Maps/Waze).
     * Ohne Hinweis nur ein leiser Strich: nichts vortäuschen.
     */
    function naviinfoZeichnen(c, e, d) {
        var n = d.navi, fam = schriftFam(e.schrift);
        if (!n) {
            c.save(); c.globalAlpha = 0.3;
            text(c, '–', e.x + e.b / 2, e.y + e.h / 2, Math.min(e.h * 0.5, e.b * 0.2), e.farbe, { gewicht: '700', familie: fam });
            c.restore();
            return;
        }
        var g = Math.min(e.h * 0.82, e.b * 0.34);
        pfeil(c, e.x + g * 0.58, e.y + e.h / 2, g, n.typ, e.farbe, true);
        var x0 = e.x + g * 1.22, br = Math.max(10, e.x + e.b - x0), px = Math.min(e.h * 0.34, br * 0.24);
        var aus = e.ausrichtung, x = aus === 'mitte' ? x0 + br / 2 : aus === 'rechts' ? x0 + br : x0;
        var al = aus === 'mitte' ? 'center' : aus === 'rechts' ? 'right' : 'left';
        c.font = '700 ' + Math.round(px) + 'px ' + fam;
        text(c, passend(c, entfernung(n.distanzM), br), x, e.y + e.h * 0.3, px, e.farbe, { ausrichtung: al, gewicht: '700', familie: fam });
        // Zweite Zeile: Ausfahrt im Kreisverkehr und Straßenname (beides nur, wenn bekannt)
        var z2 = [];
        if (zahl(n.ausfahrt) && n.ausfahrt > 0) z2.push(ausfahrtText(Math.round(n.ausfahrt)));
        if (typeof n.strasse === 'string' && n.strasse) z2.push(n.strasse);
        if (z2.length) {
            c.font = '600 ' + Math.round(px * 0.58) + 'px ' + fam;
            text(c, passend(c, z2.join('  ·  '), br), x, e.y + e.h * 0.62, px * 0.58, e.farbe, { ausrichtung: al, gewicht: '600', familie: fam });
        }
        var q = naviQuelle(n);
        if (q) {
            c.save(); c.globalAlpha = 0.75;
            text(c, q, x, e.y + e.h * 0.87, px * 0.36, e.farbe, { ausrichtung: al, gewicht: '500', familie: fam });
            c.restore();
        }
    }

    /** Kleine Kamera (Blitzer), ruhig, in der Elementfarbe. */
    function blitzerZeichen(c, x, y, g, farbe) {
        c.save();
        c.fillStyle = farbe; c.strokeStyle = farbe; c.lineWidth = Math.max(2, g * 0.08);
        rund(c, x - g * 0.45, y - g * 0.28, g * 0.9, g * 0.6, g * 0.1); c.stroke();
        c.beginPath(); c.arc(x, y + g * 0.02, g * 0.17, 0, TAU); c.fill();
        c.fillRect(x - g * 0.3, y - g * 0.42, g * 0.26, g * 0.14);
        c.restore();
    }

    /** Element „Blitzer“: nur während einer Blitzer-Warnung (Kern), sonst leer. Entfernung und Limit am Blitzer. */
    function blitzerElement(c, e, d) {
        var b = d.blitzer, fam = schriftFam(e.schrift);
        if (!b || !zahl(b.meter)) return;
        var g = Math.min(e.h * 0.8, e.b * 0.36);
        blitzerZeichen(c, e.x + g * 0.6, e.y + e.h / 2, g, e.farbe);
        var x0 = e.x + g * 1.25, br = Math.max(10, e.x + e.b - x0), px = Math.min(e.h * 0.36, br * 0.26);
        text(c, entfernung(b.meter), x0, e.y + e.h * (zahl(b.limit) ? 0.36 : 0.5), px, e.farbe, { ausrichtung: 'left', gewicht: '700', familie: fam });
        if (zahl(b.limit) && b.limit > 0) {
            text(c, wort('blitzer') + '  ' + Math.round(b.limit) + ' km/h', x0, e.y + e.h * 0.72, px * 0.5, e.farbe,
                { ausrichtung: 'left', gewicht: '600', familie: fam });
        }
    }

    /** 0.1.43.30: Text mit Zahl („{0} Aufnahmen“). */
    /** Kreisverkehr-Ausfahrt: Wort mit {n_en} (englische Ordnungszahl 1st/2nd/3rd/4th) oder {n} (Zahl);
     *  ohne Platzhalter wie bisher Zahl + Wort ("2. Ausfahrt", "2e sortie"). */
    function ordnungEn(n) { var h = n % 100, z = n % 10; return n + (h >= 11 && h <= 13 ? 'th' : z === 1 ? 'st' : z === 2 ? 'nd' : z === 3 ? 'rd' : 'th'); }
    function ausfahrtText(n) {
        var w = wort('ausfahrt');
        if (w.indexOf('{n_en}') >= 0 || w.indexOf('{n}') >= 0) return w.replace('{n_en}', ordnungEn(n)).replace('{n}', String(n));
        return n + w;
    }
    function wortN(k1, kn, n) { return n === 1 ? wort(k1) : wort(kn).replace('{0}', String(n)); }

    /** Kleines Schild (Wächter-Zeichen), ruhig, ohne Bewegung. */
    function schild(c, cx, cy, g, farbe) {
        c.save(); c.fillStyle = farbe; c.beginPath();
        c.moveTo(cx, cy - g * 0.5);
        c.lineTo(cx + g * 0.42, cy - g * 0.34);
        c.lineTo(cx + g * 0.38, cy + g * 0.08);
        c.quadraticCurveTo(cx + g * 0.3, cy + g * 0.36, cx, cy + g * 0.5);
        c.quadraticCurveTo(cx - g * 0.3, cy + g * 0.36, cx - g * 0.38, cy + g * 0.08);
        c.lineTo(cx - g * 0.42, cy - g * 0.34);
        c.closePath(); c.fill(); c.restore();
    }

    /**
     * 0.1.43.30 Element „Wächter“: nach dem Parken „n Aufnahmen – während du weg warst“, dazu „Abschreckung lief“ und
     * in P das Vorschaubild der ersten Aufnahme (nur das, was der Kern schickt). Ohne Meldung: ruhiges Schild mit „–“.
     */
    function waechterZeichnen(c, e, d) {
        var w = d.waechter, fam = schriftFam(e.schrift);
        var g = Math.min(e.h * 0.5, e.b * 0.2);
        if (!w || !(w.n > 0)) {
            c.save(); c.globalAlpha = 0.5;
            schild(c, e.x + g * 0.6, e.y + e.h / 2, g, e.farbe);
            text(c, wort('waechter') + '  –', e.x + g * 1.3, e.y + e.h / 2, Math.min(e.h * 0.3, e.b * 0.1), e.farbe, { ausrichtung: 'left', gewicht: '600', familie: fam });
            c.restore();
            return;
        }
        var x = e.x, b = e.b;
        var img = w.p && w.img && w.img.complete && w.img.naturalWidth > 0 ? w.img : null;
        if (img) {
            var ih = e.h, iw = Math.min(b * 0.5, ih * img.naturalWidth / img.naturalHeight);
            ih = iw * img.naturalHeight / img.naturalWidth;
            c.save(); rund(c, x, e.y + (e.h - ih) / 2, iw, ih, Math.min(iw, ih) * 0.08); c.clip();
            c.drawImage(img, x, e.y + (e.h - ih) / 2, iw, ih); c.restore();
            x += iw + 12; b -= iw + 12;
        } else {
            schild(c, x + g * 0.6, e.y + e.h / 2, g, e.farbe);
            x += g * 1.3; b -= g * 1.3;
        }
        if (b <= 20) return;
        var px = Math.min(e.h * 0.3, b * 0.16);
        c.font = '700 ' + Math.round(px) + 'px ' + fam;
        var zeilen = w.abschreckung > 0 ? 3 : 2;
        var y0 = e.y + e.h / 2 - (zeilen - 1) * px * 0.6;
        text(c, passend(c, wortN('waechter_1', 'waechter_n', w.n), b), x, y0, px, e.farbe, { ausrichtung: 'left', gewicht: '700', familie: fam });
        c.font = '500 ' + Math.round(px * 0.7) + 'px ' + fam;
        text(c, passend(c, wort('waechter_weg'), b), x, y0 + px * 1.2, px * 0.7, e.farbe, { ausrichtung: 'left', gewicht: '500', familie: fam });
        if (w.abschreckung > 0) text(c, passend(c, wort('waechter_abschr') + (w.abschreckung > 1 ? ' ' + w.abschreckung + '×' : ''), b),
            x, y0 + px * 2.3, px * 0.7, e.farbe, { ausrichtung: 'left', gewicht: '500', familie: fam });
    }

    /** Hat das gezeichnete Design ein Wächter-Element (dann keine eigene Zeile)? */
    function hatWaechterElement(d) {
        var e = d.design === EIGEN && d.eigen && d.eigen.version === E.VERSION_FREI ? d.eigen
            : d.design === ABSCHNITTE ? d.abschnitte : null;
        if (!e || !e.elemente) return false;
        for (var i = 0; i < e.elemente.length; i++) if (e.elemente[i] && e.elemente[i].typ === 'waechter') return true;
        return false;
    }

    /**
     * 0.1.43.30: ruhige Zeile „Während du weg warst: n Aufnahmen“ unten über jedem Design, nur in P, nur mit
     * eingeschaltetem Hinweis, nicht während einer Warnzeile und nicht, wenn das Design selbst ein Wächter-Element hat.
     */
    function waechterZeile(c, w, h, d) {
        var m = d.waechter;
        if (!m || !(m.n > 0) || !m.hinweis || !m.p || (d.warn && d.warn.hinweis) || hatWaechterElement(d)) return;
        var lh = Math.max(26, Math.round(h * 0.08)), y = h - lh;
        c.save(); c.globalAlpha = 0.82; c.fillStyle = '#000000'; c.fillRect(0, y, w, lh); c.restore();
        var t = wortN('waechter_zeile_1', 'waechter_zeile_n', m.n);
        c.font = '600 ' + Math.round(lh * 0.55) + 'px ' + COND;
        var tb = c.measureText(t).width, sx = w / 2 - tb / 2 - lh * 0.5;
        schild(c, sx, y + lh / 2, lh * 0.6, '#FFFFFF');
        text(c, t, w / 2 + lh * 0.1, y + lh / 2, lh * 0.55, '#FFFFFF', { gewicht: '600', familie: COND });
    }

    /** Eine ruhige Hinweiszeile unten, nur bei aktiver Warnung (Kern, Hysterese 10 s). */
    function hinweisZeile(c, d, hg) {
        var k = d.warn && d.warn.hinweis;
        if (!k) return;
        var h = 38, y = E.HOEHE - h, grund = hg.farbe;
        c.save(); c.globalAlpha = 0.92; c.fillStyle = grund; c.fillRect(0, y, E.BREITE, h); c.restore();
        var wf = warnFarbe([grund]);
        text(c, '⚠  ' + wort(k), E.BREITE / 2, y + h / 2, 26, wf, { gewicht: '700', familie: COND });
    }

    /** Element mit Warnfarbe zeichnen: Farbe (und Akzent) statisch ersetzt, dazu das Zeichen. */
    function mitWarnung(e, wf) {
        var k = {};
        for (var s in e) if (e.hasOwnProperty(s)) k[s] = e[s];
        k.farbe = wf;
        if (k.akzent) k.akzent = wf;
        if (k.akzent2) k.akzent2 = wf;
        return k;
    }

    // ------------------------------------------------------------ 0.1.43.28 „3 Abschnitte“ (wie TachoAbschnitte.java)

    var AB = {
        PLAETZE: ['links', 'mitte', 'rechts'],
        WAHL: ['tempo', 'karte', 'navi', 'medien', 'reifen', 'verbrauch', 'uhr'],
        STANDARD: ['navi', 'tempo', 'reifen'],
        X: [12, 342, 672], Y: 12, B: 316, H: 426, HG: '#0B1117', KARTE_HG: '#16212C'
    };

    /** Eingabe {links, mitte, rechts} prüfen. Ergebnis { wahl: {links, mitte, rechts}, warnungen }. */
    function abschnittePruefen(roh) {
        var warn = [], w = [], i;
        for (i = 0; i < 3; i++) {
            var v = roh && typeof roh[AB.PLAETZE[i]] === 'string' ? roh[AB.PLAETZE[i]].trim().toLowerCase() : '';
            if (AB.WAHL.indexOf(v) >= 0) { w.push(v); continue; }
            w.push(AB.STANDARD[i]);
            if (roh && roh.hasOwnProperty(AB.PLAETZE[i]) && warn.indexOf('unbekannt') < 0) warn.push('unbekannt');
        }
        var tempo = false, karte = false;
        for (i = 0; i < 3; i++) {
            if (w[i] === 'tempo') {
                if (tempo) { w[i] = 'uhr'; if (warn.indexOf('tempo_einmal') < 0) warn.push('tempo_einmal'); }
                tempo = true;
            } else if (w[i] === 'karte') {
                if (karte) { w[i] = 'navi'; if (warn.indexOf('karte_einmal') < 0) warn.push('karte_einmal'); }
                karte = true;
            }
        }
        if (!tempo) { w[1] = 'tempo'; warn.push('tempo_mitte'); }
        return { wahl: { links: w[0], mitte: w[1], rechts: w[2] }, warnungen: warn };
    }

    /** Wahl → Design Version 2 (ungeprüft; pruefeFrei folgt). */
    function abschnitteFrei(wahl) {
        var el = [], i;
        function e(typ, x, y, b, h) { return { typ: typ, x: x, y: y, b: b, h: h, farbe: '#FFFFFF' }; }
        for (i = 0; i < 3; i++) el.push({ typ: 'flaeche', x: AB.X[i], y: AB.Y, b: AB.B, h: AB.H, farbe: AB.KARTE_HG, ecken: 8 });
        for (i = 0; i < 3; i++) {
            var bx = AB.X[i], Y = AB.Y, was = wahl[AB.PLAETZE[i]], x;
            if (was === 'tempo') {
                x = e('rund', bx + 8, Y + 20, 300, 300); x.wert = 'tempo'; x.form = 'ring'; x.akzent = '#B5F23D'; el.push(x);
                el.push(e('gang', bx + 58, Y + 330, 200, 80));
            } else if (was === 'karte') {
                x = e('karte', bx + 6, Y + 6, 304, 414); x.blick = 'fahrt'; x.rahmen = 0; x.akzent = '#35D0E6'; el.push(x);
            } else if (was === 'navi') el.push(e('navi', bx + 18, Y + 60, 280, 300));
            else if (was === 'medien') el.push(e('medien', bx + 16, Y + 120, 284, 190));
            else if (was === 'reifen') el.push(e('reifen', bx + 18, Y + 40, 280, 346));
            else if (was === 'verbrauch') { x = e('verbrauch', bx + 16, Y + 80, 284, 266); x.art = 'beide'; el.push(x); }
            else {
                el.push(e('uhr', bx + 16, Y + 60, 284, 150));
                x = e('zahl', bx + 16, Y + 230, 284, 120); x.wert = 'reichweite'; el.push(x);
            }
        }
        return { format: E.FORMAT, version: E.VERSION_FREI, basis: 'klar', hintergrund: { art: 'farbe', farbe: AB.HG }, elemente: el };
    }

    /** Fertig geprüftes Design zu einer Wahl (für Vorschau und Seite). */
    function abschnitteDesign(roh) { return pruefeFrei(abschnitteFrei(abschnittePruefen(roh).wahl)).eigen; }

    // ------------------------------------------------------------ Version 3: neue Elemente (05.12.2026)

    /** Anteil 0..1 eines Werts auf der Skala des Elements, null ohne Wert. */
    function anteilVon(e, d) {
        var w = wertVon(e.wert, d);
        return w.v === null ? null : clamp((w.v - e.min) / (e.max - e.min), 0, 1);
    }

    /** Segment-Balken: n Felder mit Lücke, voll bis zum Wert, wahlweise Verlauf akzent -> akzent2. */
    function segmenteZeichnen(c, e, d) {
        var a = anteilVon(e, d), n = e.anzahl, senk = e.richtung === 'senkrecht';
        var lang = senk ? e.h : e.b, schritt = lang / n, l = schritt * e.luecke / 100, voll = a === null ? 0 : Math.round(a * n);
        c.save();
        for (var i = 0; i < n; i++) {
            var an = i < voll;
            c.globalAlpha = an ? 1 : 0.25;
            c.fillStyle = an ? (e.akzent2 ? mischeHex(e.akzent, e.akzent2, n > 1 ? i / (n - 1) : 0) : e.akzent) : e.farbe;
            if (senk) c.fillRect(e.x, e.y + e.h - (i + 1) * schritt + l / 2, e.b, schritt - l);
            else c.fillRect(e.x + i * schritt + l / 2, e.y, schritt - l, e.h);
        }
        c.restore();
    }

    /** LED-Reihe: runde Punkte, unten/links akzent, oben/rechts akzent2, voll bis zum Wert. */
    function ledsZeichnen(c, e, d) {
        var a = anteilVon(e, d), n = e.anzahl, senk = e.richtung === 'senkrecht';
        var schritt = (senk ? e.h : e.b) / n, r = Math.min(schritt * 0.36, (senk ? e.b : e.h) * 0.45), voll = a === null ? 0 : Math.round(a * n);
        c.save();
        for (var i = 0; i < n; i++) {
            var x = senk ? e.x + e.b / 2 : e.x + (i + 0.5) * schritt, y = senk ? e.y + e.h - (i + 0.5) * schritt : e.y + e.h / 2;
            c.globalAlpha = i < voll ? 1 : 0.25;
            c.fillStyle = i < voll ? mischeHex(e.akzent, e.akzent2, n > 1 ? i / (n - 1) : 0) : e.farbe;
            c.beginPath(); c.arc(x, y, r, 0, TAU); c.fill();
        }
        c.restore();
    }

    /** Eigene, einfache Strichzeichen (keine Fremd-Icons). Mittig in der Box. */
    function symbolZeichnen(c, e) {
        var g = Math.min(e.b, e.h), cx = e.x + e.b / 2, cy = e.y + e.h / 2;
        c.save();
        if (e.form !== 'frei' && e.rahmen > 0) {
            c.strokeStyle = e.akzent; c.lineWidth = e.rahmen;
            if (e.form === 'kreis') { c.beginPath(); c.arc(cx, cy, g / 2 - e.rahmen / 2, 0, TAU); c.stroke(); }
            else { rund(c, e.x + e.rahmen / 2, e.y + e.rahmen / 2, e.b - e.rahmen, e.h - e.rahmen, g * 0.16); c.stroke(); }
        }
        var s = (e.form === 'frei' ? g * 0.84 : g * 0.56) / 2;
        c.strokeStyle = e.farbe; c.fillStyle = e.farbe; c.lineWidth = Math.max(1.5, s * 0.16); c.lineCap = 'round'; c.lineJoin = 'round';
        function L(pts) { c.beginPath(); c.moveTo(cx + pts[0] * s, cy + pts[1] * s); for (var i = 2; i < pts.length; i += 2) c.lineTo(cx + pts[i] * s, cy + pts[i + 1] * s); c.stroke(); }
        function R(x, y, b, h, r) { rund(c, cx + x * s, cy + y * s, b * s, h * s, r * s); c.stroke(); }
        function K(x, y, r, voll) { c.beginPath(); c.arc(cx + x * s, cy + y * s, r * s, 0, TAU); if (voll) c.fill(); else c.stroke(); }
        switch (e.zeichen) {
            case 'akku': R(-0.8, -0.5, 1.5, 1.0, 0.12); L([0.86, -0.18, 0.86, 0.18]); L([-0.5, 0, -0.1, 0]); L([-0.3, -0.2, -0.3, 0.2]); L([0.15, 0, 0.45, 0]); break;
            case 'akkutemp': R(-0.9, 0.1, 1.2, 0.75, 0.1); L([0.45, 0.32, 0.45, 0.62]); L([0.55, -0.9, 0.55, -0.05]); K(0.55, 0.05, 0.16, true); L([0.75, -0.7, 0.9, -0.7]); L([0.75, -0.45, 0.9, -0.45]); break;
            case 'thermometer': L([0, -0.9, 0, 0.35]); K(0, 0.6, 0.3, false); K(0, 0.6, 0.12, true); L([0.3, -0.6, 0.5, -0.6]); L([0.3, -0.3, 0.5, -0.3]); L([0.3, 0, 0.5, 0]); break;
            case 'blitz': L([0.15, -0.95, -0.45, 0.1, 0.05, 0.1, -0.15, 0.95, 0.45, -0.1, -0.05, -0.1, 0.15, -0.95]); break;
            case 'blatt': c.beginPath(); c.moveTo(cx - 0.7 * s, cy + 0.7 * s); c.quadraticCurveTo(cx - 0.75 * s, cy - 0.75 * s, cx + 0.8 * s, cy - 0.8 * s);
                c.quadraticCurveTo(cx + 0.75 * s, cy + 0.75 * s, cx - 0.7 * s, cy + 0.7 * s); c.stroke(); L([-0.7, 0.7, 0.3, -0.3]); break;
            case 'stecker': R(-0.45, -0.35, 0.9, 0.7, 0.15); L([-0.2, -0.35, -0.2, -0.8]); L([0.2, -0.35, 0.2, -0.8]); L([0, 0.35, 0, 0.9]); break;
            case 'reifen': K(0, 0, 0.85, false); K(0, 0, 0.35, false); L([0, -0.85, 0, -0.35]); L([0, 0.35, 0, 0.85]); L([-0.85, 0, -0.35, 0]); L([0.35, 0, 0.85, 0]); break;
            case 'tacho': c.beginPath(); c.arc(cx, cy + 0.25 * s, 0.85 * s, Math.PI * 1.05, Math.PI * 1.95); c.stroke(); L([0, 0.25, 0.45, -0.3]); K(0, 0.25, 0.1, true); break;
            case 'uhr': K(0, 0, 0.85, false); L([0, -0.5, 0, 0, 0.4, 0.25]); break;
            case 'navi': L([0, -0.9, 0.7, 0.8, 0, 0.4, -0.7, 0.8, 0, -0.9]); break;
            case 'musik': L([-0.35, 0.55, -0.35, -0.75, 0.6, -0.95, 0.6, 0.35]); K(-0.6, 0.55, 0.27, true); K(0.35, 0.35, 0.27, true); break;
            case 'auto': R(-0.85, -0.1, 1.7, 0.55, 0.15); L([-0.6, -0.1, -0.35, -0.6, 0.35, -0.6, 0.6, -0.1]); K(-0.5, 0.55, 0.17, true); K(0.5, 0.55, 0.17, true); break;
            case 'gang': R(-0.75, -0.75, 1.5, 1.5, 0.25); L([-0.3, -0.35, -0.3, 0.35]); L([-0.3, 0, 0.3, 0]); L([0.3, -0.35, 0.3, 0.35]); break;
            case 'limit': c.save(); c.strokeStyle = '#C8102E'; c.lineWidth = s * 0.22; K(0, 0, 0.78, false); c.restore(); break;
            default: break;
        }
        c.restore();
    }

    /** Kamera-Feld: Rahmen und ein gedämpftes Kamerazeichen; das Bild legt die Tacho-Ansicht genau hier hinein. */
    function kameraZeichnen(c, e, d) {
        var r = e.rahmen || 0, g = Math.min(e.b, e.h) * 0.14, cx = e.x + e.b / 2, cy = e.y + e.h / 2;
        c.save();
        if (r > 0) { c.strokeStyle = e.akzent; c.lineWidth = r; rund(c, e.x + r / 2, e.y + r / 2, e.b - r, e.h - r, Math.min(e.b, e.h) * 0.06); c.stroke(); }
        if (d && d.ansicht) {
            // Kamerabild läuft: Feld innen schwarz, das Bild legt die Tacho-Ansicht genau darüber (ansichtBereich)
            c.fillStyle = '#000000'; c.fillRect(e.x + r, e.y + r, e.b - 2 * r, e.h - 2 * r);
            c.restore();
            return;
        }
        c.globalAlpha = 0.45; c.strokeStyle = e.farbe; c.lineWidth = Math.max(2, g * 0.14); c.lineJoin = 'round';
        rund(c, cx - g * 1.2, cy - g * 0.7, g * 1.7, g * 1.4, g * 0.2); c.stroke();
        c.beginPath(); c.moveTo(cx + g * 0.5, cy - g * 0.2); c.lineTo(cx + g * 1.2, cy - g * 0.6); c.lineTo(cx + g * 1.2, cy + g * 0.6); c.lineTo(cx + g * 0.5, cy + g * 0.2); c.stroke();
        c.restore();
    }

    function elementZeichnen(c, e, d, jetzt) {
        var fam = schriftFam(e.schrift);
        switch (e.typ) {
            case 'rund': instrument(c, e, d); return;
            case 'zahl': { var w = wertVon(e.wert, d); textBox(c, w.t, w.e, e.x, e.y, e.b, e.h, e.farbe, fam, e.ausrichtung); return; }
            case 'balken': balkenZeichnen(c, e, d); return;
            case 'gang': textBox(c, d.gang || '–', '', e.x, e.y, e.b, e.h, e.farbe, fam, e.ausrichtung); return;
            case 'uhr': textBox(c, uhr(jetzt), '', e.x, e.y, e.b, e.h, e.farbe, fam, e.ausrichtung); return;
            case 'app': appZeichnen(c, e); return;
            case 'navi': {
                // Nur aus der Panoptes-Navigation; ohne Route bleibt das Feld leer (nichts vortäuschen).
                var n = d.navi;
                if (!n) return;
                var g = Math.min(e.b, e.h * 0.72);
                pfeil(c, e.x + e.b / 2, e.y + e.h * 0.38, g, n.typ, e.farbe, true);
                text(c, entfernung(n.distanzM), e.x + e.b / 2, e.y + e.h * 0.86, e.h * 0.2, e.farbe, { gewicht: '700', familie: fam });
                return;
            }
            case 'karte': karteZeichnen(c, e, d); return;
            case 'reifen': reifenZeichnen(c, e, d, !!(d.warn && d.warn.reifen), e.farbe); return;
            case 'verbrauch': verbrauchZeichnen(c, e, d); return;
            case 'limit': limitZeichnen(c, e, d, !!(d.warn && d.warn.tempo), e.farbe); return;
            case 'medien': medienZeichnen(c, e, d); return;
            case 'naviinfo': naviinfoZeichnen(c, e, d); return;
            case 'blitzer': blitzerElement(c, e, d); return;
            case 'waechter': waechterZeichnen(c, e, d); return;
            case 'ring': {
                var r = Math.max(1, Math.min(e.b, e.h) / 2 - e.dicke / 2);
                c.save(); c.strokeStyle = e.farbe; c.lineWidth = e.dicke;
                c.beginPath(); c.arc(e.x + e.b / 2, e.y + e.h / 2, r, 0, TAU); c.stroke(); c.restore();
                return;
            }
            case 'linie': {
                c.save(); c.strokeStyle = e.farbe; c.lineWidth = e.dicke; c.lineCap = 'round'; c.beginPath();
                if (e.b >= e.h) { c.moveTo(e.x, e.y + e.h / 2); c.lineTo(e.x + e.b, e.y + e.h / 2); }
                else { c.moveTo(e.x + e.b / 2, e.y); c.lineTo(e.x + e.b / 2, e.y + e.h); }
                c.stroke(); c.restore();
                return;
            }
            case 'flaeche':
                if (e.schraeg) { schraegZeichnen(c, e); return; }
                c.save(); rund(c, e.x, e.y, e.b, e.h, Math.min(e.b, e.h) / 2 * e.ecken / 100); c.fillStyle = e.farbe; c.fill();
                if (e.rand) {
                    rund(c, e.x + e.rand / 2, e.y + e.rand / 2, e.b - e.rand, e.h - e.rand, Math.max(0, Math.min(e.b, e.h) / 2 * e.ecken / 100 - e.rand / 2));
                    c.strokeStyle = e.randfarbe; c.lineWidth = e.rand; c.stroke();
                }
                c.restore();
                return;
            case 'segmente': segmenteZeichnen(c, e, d); return;
            case 'leds': ledsZeichnen(c, e, d); return;
            case 'symbol': symbolZeichnen(c, e); return;
            case 'text': textBox(c, wort('w_' + e.wort).toUpperCase(), '', e.x, e.y, e.b, e.h, e.farbe, fam, e.ausrichtung); return;
            case 'modus': textBox(c, d.fahrmodus && E.MODI.indexOf(d.fahrmodus) >= 0 ? wort('m_' + d.fahrmodus).toUpperCase() : '–', '', e.x, e.y, e.b, e.h, e.farbe, fam, e.ausrichtung); return;
            case 'kamera': kameraZeichnen(c, e, d); return;
            case 'verlauf': {
                c.save();
                var gr = e.richtung === 'senkrecht' ? c.createLinearGradient(0, e.y, 0, e.y + e.h) : c.createLinearGradient(e.x, 0, e.x + e.b, 0);
                gr.addColorStop(0, e.farbe); gr.addColorStop(1, e.farbe2);
                c.fillStyle = gr; c.fillRect(e.x, e.y, e.b, e.h); c.restore();
                return;
            }
            default: return;
        }
    }

    // ------------------------------------------------------------ Stil-Paket zeichnen (statisch, nichts bewegt sich)

    function kombiPfad(c) {
        var p = E.KOMBI;
        c.beginPath();
        c.moveTo(p[0], p[1]);
        for (var i = 2; i < p.length; i += 2) c.lineTo(p[i], p[i + 1]);
        c.closePath();
    }
    /** Umriss eines Kombi-Instruments: Hintergrund nur innen, feine helle Kante, oben ein leichter Glanz. */
    function kombiZeichnen(c, hg) {
        c.save();
        kombiPfad(c); c.clip();
        hgFuellen(c, 0, 0, E.BREITE, E.HOEHE, hg);
        var g = c.createLinearGradient(0, 0, 0, E.HOEHE * 0.45);
        g.addColorStop(0, 'rgba(255,255,255,0.07)'); g.addColorStop(1, 'rgba(255,255,255,0)');
        c.fillStyle = g; c.fillRect(0, 0, E.BREITE, E.HOEHE * 0.45);
        c.restore();
        c.save();
        kombiPfad(c);
        c.lineJoin = 'round'; c.lineWidth = 3; c.strokeStyle = 'rgba(255,255,255,0.22)'; c.stroke();
        c.restore();
    }
    /** Ruhiger Schein um das Element in seiner Akzent- bzw. Schriftfarbe (Canvas-Schatten, kein Blinken). */
    function leuchtend(c, el, s, zeichnen) {
        var f = el.akzent && el.typ !== 'symbol' ? el.akzent : el.farbe;
        c.save();
        c.shadowColor = f;
        c.shadowBlur = [0, 8, 16, 26][el.leuchten] * s;
        zeichnen();
        c.restore();
    }
    /** Lünette in Metall: heller-dunkler Verlauf als Ring außen um den Bogen (nur Gestaltung, keine Information). */
    function luenetteMetall(c, cx, cy, r) {
        var ra = r * 1.13, g = c.createLinearGradient(cx - ra, cy - ra, cx + ra, cy + ra);
        g.addColorStop(0, '#F4F6F8'); g.addColorStop(0.3, '#8A9098'); g.addColorStop(0.55, '#E2E5E9');
        g.addColorStop(0.8, '#50555C'); g.addColorStop(1, '#C9CDD2');
        c.save();
        c.globalAlpha = 1;
        c.strokeStyle = g; c.lineWidth = r * 0.06;
        c.beginPath(); c.arc(cx, cy, ra, 0, TAU); c.stroke();
        c.strokeStyle = 'rgba(0,0,0,0.55)'; c.lineWidth = r * 0.015;
        c.beginPath(); c.arc(cx, cy, ra - r * 0.04, 0, TAU); c.stroke();
        c.restore();
    }
    /** Feine Skala: 50 kleine Striche zwischen den großen. */
    function feineStriche(c, e, cx, cy, r, von, spanne) {
        c.save();
        c.globalAlpha = 0.45; c.strokeStyle = e.farbe; c.lineWidth = Math.max(1, r * 0.009);
        for (var i = 0; i <= 50; i++) {
            if (i % 5 === 0) continue;
            var wi = von + spanne * i / 50;
            c.beginPath();
            c.moveTo(cx + Math.cos(wi) * (r - r * 0.06), cy + Math.sin(wi) * (r - r * 0.06));
            c.lineTo(cx + Math.cos(wi) * (r - r * 0.1), cy + Math.sin(wi) * (r - r * 0.1));
            c.stroke();
        }
        c.restore();
    }
    /** Schräge Kachel (Parallelogramm um die Mitte), mit Rand wie die gerade Fläche. */
    function schraegZeichnen(c, e) {
        var v = Math.tan(e.schraeg * Math.PI / 180) * e.h / 2;
        c.save();
        c.beginPath();
        c.moveTo(e.x + v, e.y); c.lineTo(e.x + e.b + v, e.y); c.lineTo(e.x + e.b - v, e.y + e.h); c.lineTo(e.x - v, e.y + e.h);
        c.closePath();
        c.fillStyle = e.farbe; c.fill();
        if (e.rand) { c.lineJoin = 'round'; c.strokeStyle = e.randfarbe; c.lineWidth = e.rand; c.stroke(); }
        c.restore();
    }
    /** Reifendruck mit Auto-Draufsicht (eigene Zeichnung): Karosserie, Scheiben, vier Räder, Werte an den Ecken. */
    function reifenAuto(c, e, d, warn, wf) {
        var r = d.reifen, w = d.warn || {}, fam = schriftFam(e.schrift);
        var bw = Math.min(e.b * 0.34, e.h * 0.42), bh = e.h * 0.8, bx = e.x + (e.b - bw) / 2, by = e.y + e.h * 0.12;
        c.save();
        // Karosserie: leichter Verlauf in der Elementfarbe, Kontur
        var g = c.createLinearGradient(bx, 0, bx + bw, 0);
        g.addColorStop(0, 'rgba(255,255,255,0.04)'); g.addColorStop(0.5, 'rgba(255,255,255,0.16)'); g.addColorStop(1, 'rgba(255,255,255,0.04)');
        rund(c, bx, by, bw, bh, bw * 0.38); c.fillStyle = g; c.fill();
        c.globalAlpha = 0.7; c.strokeStyle = e.farbe; c.lineWidth = Math.max(2, bw * 0.03); c.stroke();
        // Scheiben vorne und hinten, Dach
        c.globalAlpha = 0.45;
        c.beginPath(); c.moveTo(bx + bw * 0.16, by + bh * 0.3); c.quadraticCurveTo(bx + bw / 2, by + bh * 0.2, bx + bw * 0.84, by + bh * 0.3);
        c.lineTo(bx + bw * 0.78, by + bh * 0.4); c.lineTo(bx + bw * 0.22, by + bh * 0.4); c.closePath(); c.stroke();
        c.beginPath(); c.moveTo(bx + bw * 0.2, by + bh * 0.78); c.lineTo(bx + bw * 0.8, by + bh * 0.78);
        c.lineTo(bx + bw * 0.76, by + bh * 0.86); c.lineTo(bx + bw * 0.24, by + bh * 0.86); c.closePath(); c.stroke();
        rund(c, bx + bw * 0.24, by + bh * 0.44, bw * 0.52, bh * 0.3, bw * 0.08); c.stroke();
        c.restore();
        var px = Math.min(e.h * 0.13, e.b * 0.11);
        text(c, 'bar', e.x + e.b / 2, e.y + e.h * 0.05, px * 0.55, e.farbe, { gewicht: '600', familie: fam });
        for (var i = 0; i < 4; i++) {
            var v = r && zahl(r[i]) ? r[i] : null, tief = warn && w.raeder && w.raeder[i], f = tief ? wf : e.farbe;
            var links = i % 2 === 0, oben = i < 2;
            var rx = links ? bx - bw * 0.1 : bx + bw * 0.96, ry = by + (oben ? bh * 0.14 : bh * 0.68);
            c.save(); c.globalAlpha = tief ? 1 : 0.75; c.fillStyle = f; rund(c, rx, ry, bw * 0.14, bh * 0.18, bw * 0.04); c.fill(); c.restore();
            text(c, v === null ? '–' : komma(v), links ? bx - bw * 0.18 : bx + bw * 1.18, ry + bh * 0.09, px, f,
                { gewicht: '700', familie: fam, ausrichtung: links ? 'right' : 'left' });
        }
    }

    /** Version 2 zeichnen: Fläche mittig, Hintergrund über das ganze Bild. Nichts blinkt, nichts pulsiert. */
    function zeichneFrei(c, w, h, e, d, jetzt) {
        var s = Math.min(w / E.BREITE, h / E.HOEHE), ox = (w - E.BREITE * s) / 2, oy = (h - E.HOEHE * s) / 2;
        var kombi = e.hintergrund.form === 'kombi';
        if (kombi) { c.fillStyle = '#000000'; c.fillRect(0, 0, w, h); } else hgFuellen(c, 0, 0, w, h, e.hintergrund);
        c.save();
        c.translate(ox, oy);
        c.scale(s, s);
        if (kombi) kombiZeichnen(c, e.hintergrund);
        if (e.bild) {
            var im = bildVon(e.bild);
            if (im.complete && im.naturalWidth) {
                var k = Math.max(E.BREITE / im.naturalWidth, E.HOEHE / im.naturalHeight);
                var iw = im.naturalWidth * k, ih = im.naturalHeight * k;
                c.save();
                c.beginPath(); c.rect(0, 0, E.BREITE, E.HOEHE); c.clip();
                c.drawImage(im, (E.BREITE - iw) / 2, (E.HOEHE - ih) / 2, iw, ih);
                c.globalAlpha = E.SCHLEIER;
                hgFuellen(c, 0, 0, E.BREITE, E.HOEHE, e.hintergrund);
                c.restore();
            }
        }
        for (var i = 0; i < e.elemente.length; i++) {
            var el = e.elemente[i];
            if (el.typ === 'karte') {
                // Schleierfarbe = Fläche hinter dem Kasten (wie bei der Prüfung)
                var kopie = {};
                for (var schl in el) if (el.hasOwnProperty(schl)) kopie[schl] = el[schl];
                kopie.schleier = dahinter(e.elemente, i, e.hintergrund, false)[0];
                el = kopie;
            } else if (infoTyp(el.typ)) {
                // 0.1.43.16: Infoelement auf der Karte bekommt eine eigene Unterlage (Farbe der Fläche hinter der Karte),
                // denn das Kartenbild ist nur noch schwach abgedunkelt. Geprüft wird gegen genau diese Farbe.
                var kj = karteUnter(e.elemente, i);
                if (kj >= 0) {
                    c.save();
                    rund(c, el.x, el.y, el.b, el.h, Math.min(el.b, el.h) * 0.12);
                    c.fillStyle = karteUnterlage(e.elemente, kj, e.hintergrund); c.fill();
                    c.restore();
                }
            }
            // 0.1.43.28 (Punkt 2): statische Warnfarbe + Zeichen, nie blinkend. Reifen färbt nur die betroffenen Räder.
            if (infoTyp(el.typ) && warntElement(el, d)) {
                var wf = warnFarbe(dahinter(e.elemente, i, e.hintergrund, !!e.bild));
                if (el.typ === 'reifen') reifenZeichnen(c, el, d, true, wf);
                else if (el.typ === 'limit') limitZeichnen(c, el, d, true, wf);
                else elementZeichnen(c, mitWarnung(el, wf), d, jetzt);
                warnZeichen(c, el, wf, dahinter(e.elemente, i, e.hintergrund, false)[0]);
                continue;
            }
            if (el.leuchten) leuchtend(c, el, s, function () { elementZeichnen(c, el, d, jetzt); });
            else elementZeichnen(c, el, d, jetzt);
        }
        hinweisZeile(c, d, e.hintergrund);
        c.restore();
    }

    /** Farbsatz für die Ansicht-Leiste (Kamera/Video) bei Version 2: Ziffern weiß oder schwarz, je nach Hintergrund. */
    function freiThema(e) {
        var bg = e.hintergrund.farbe, fg = kontrast('#FFFFFF', bg) >= kontrast('#000000', bg) ? '#FFFFFF' : '#000000';
        return { bg0: bg, bg1: bg, fg: fg, familie: COND };
    }

    // ------------------------------------------------------------ Gesamtbild

    // ------------------------------------------------------------ Einhängestelle „Ansicht“ (0.1.42, für T3 Kamera/Video)
    // Ist eine Ansicht an (t.ansicht(true)), zeichnet das Design nur eine ruhige Leiste unten (Tempo, Gang, Akku, Uhr)
    // und lässt darüber das Feld ansichtBereich(w, h) frei (schwarz). Das Kamera-/Videobild legt tacho-ansichten.js
    // als eigenes Element genau über dieses Feld; Tempo bleibt immer sichtbar. Das Design selbst bleibt gewählt.

    /** v3: Kamera-Feld des gezeigten freien Designs (oder null). */
    function kameraElement(e) {
        if (!frei(e) || !e.elemente) return null;
        for (var i = 0; i < e.elemente.length; i++) if (e.elemente[i] && e.elemente[i].typ === 'kamera') return e.elemente[i];
        return null;
    }
    /** Rechteck des Kamera-Felds in CSS-Pixeln des Canvas, innen am Rahmen; null ohne Kamera-Feld. */
    function kameraBereich(e, w, h) {
        var k = kameraElement(e);
        if (!k) return null;
        var s = Math.min(w / E.BREITE, h / E.HOEHE), ox = (w - E.BREITE * s) / 2, oy = (h - E.HOEHE * s) / 2, r = k.rahmen || 0;
        return { x: ox + (k.x + r) * s, y: oy + (k.y + r) * s, w: (k.b - 2 * r) * s, h: (k.h - 2 * r) * s };
    }

    function leisteHoehe(w, h) { return Math.round(Math.min(h, w / 2.2) * 0.22); }

    /** Freies Feld für eine Ansicht in CSS-Pixeln der Zeichenfläche: {x, y, w, h}. */
    function ansichtBereich(w, h) { return { x: 0, y: 0, w: w, h: Math.max(0, h - leisteHoehe(w, h)) }; }

    function zeichneAnsichtLeiste(c, w, h, u, th, d, jetzt) {
        var lh = leisteHoehe(w, h), y0 = h - lh, y = y0 + lh / 2;
        c.fillStyle = '#000000';
        c.fillRect(0, 0, w, y0);
        c.fillStyle = th.bg1;
        c.fillRect(0, y0, w, lh);
        var fam = th.familie || COND;
        text(c, zahl(d.kmh) ? String(Math.round(d.kmh)) : '–', w * 0.42, y, lh * 0.72, th.fg, { ausrichtung: 'right', gewicht: '700', familie: fam });
        text(c, 'km/h', w * 0.43, y + lh * 0.12, lh * 0.2, th.fg, { ausrichtung: 'left', familie: fam });
        text(c, d.gang || '–', w * 0.56, y, lh * 0.5, th.fg, { gewicht: '700', familie: fam });
        text(c, zahl(d.soc) ? Math.round(d.soc) + ' %' : '– %', w - u * 4, y, lh * 0.3, th.fg, { ausrichtung: 'right', gewicht: '600', familie: fam });
        text(c, uhr(jetzt), u * 4, y, lh * 0.3, th.fg, { ausrichtung: 'left', familie: fam });
    }

    function zeichne(c, w, h, d, st, jetzt) {
        zeichneDesign(c, w, h, d, st, jetzt);
        if (!d.ansicht) waechterZeile(c, w, h, d);
    }

    function zeichneDesign(c, w, h, d, st, jetzt) {
        var dsg = design(d.design);
        // Einheit: 1 u = 1 % der Höhe, aber nie breiter als das Bild bei 2,2:1 trägt.
        var u = Math.min(h, w / 2.2) / 100;
        if (d.ansicht && !(dsg === EIGEN && kameraElement(d.eigen))) {
            var ath = dsg === ABSCHNITTE ? freiThema(d.abschnitte || abschnitteDesign(null))
                : dsg !== EIGEN ? THEMEN[dsg] : d.eigen && frei(d.eigen) ? freiThema(d.eigen)
                : eigenThema(d.eigen && d.eigen.farben ? d.eigen : standardEigen());
            zeichneAnsichtLeiste(c, w, h, u, ath, d, jetzt);
            return;
        }
        if (dsg === EIGEN && d.eigen && frei(d.eigen)) { zeichneFrei(c, w, h, d.eigen, d, jetzt); return; }
        if (dsg === ABSCHNITTE) { zeichneFrei(c, w, h, d.abschnitte || abschnitteDesign(null), d, jetzt); return; }
        if (dsg === EIGEN) { zeichneEigen(c, w, h, u, d.eigen, d, st, jetzt); return; }
        var th = THEMEN[dsg];
        if (EXTRA[dsg]) { EXTRA[dsg].zeichne(c, w, h, u, th, d, st, jetzt, HILFE); return; }
        hintergrund(c, w, h, th, dsg);
        kopfzeile(c, w, h, u, th, d, jetzt);
        if (dsg === 'horizont') {
            horizont(c, w, h, u, th, d, st);
            return;
        }
        var cy = h * 0.53;
        var r = Math.min(h * 0.33, w * 0.14);
        var lx = Math.max(r * 1.25, w * 0.17), rx = w - lx;
        if (dsg === 'route') {
            r *= 0.9;
            lx = Math.max(r * 1.2, w * 0.13); rx = w - lx;
            var mx = lx + r * 1.35, mw = rx - r * 1.35 - mx;
            routeSkizze(c, mx, u * 14, mw, h - u * 30, u, th, d);
        } else {
            mitte(c, w / 2, cy, (rx - lx) - r * 2.6, h * 0.62, u, th, d);
        }
        ringKw(c, lx, cy, r, u, th, d, st);
        ringTempo(c, rx, cy, r, u, th, d);
        fusszeile(c, w, h, u, th, d);
    }

    // ------------------------------------------------------------ Laufzeit

    var GLEITEND = ['kmh', 'kw', 'soc'];
    var GLEITEN = 9;   // 1/s
    var MIN_BILD_MS = 32;   // Obergrenze ~30 Bilder/s, schont schwache Head-Units

    function geprueft(e) {
        var g = e ? pruefeEigen(e) : null;
        return g ? g.eigen : null;
    }

    function create(canvas, opt) {
        opt = opt || {};
        var c = canvas.getContext('2d');
        var ziel = { design: design(opt.design) };
        var anz = { design: ziel.design, eigen: geprueft(opt.eigen) };
        var st = { kwMax: 150 };
        var lauf = true, letzt = 0, letztesBild = 0, letzteUhr = '', dpr = 1, w = 0, h = 0, neu = true, eigenStand = '';
        var waechterBild = { stand: '', img: null };

        function groesse() {
            dpr = Math.min(2, window.devicePixelRatio || 1);
            var bw = canvas.clientWidth || canvas.width, bh = canvas.clientHeight || canvas.height;
            if (Math.round(bw * dpr) !== canvas.width || Math.round(bh * dpr) !== canvas.height) {
                canvas.width = Math.round(bw * dpr);
                canvas.height = Math.round(bh * dpr);
            }
            w = bw; h = bh;
        }

        function bild(t) {
            if (!lauf) return;
            var dt = letzt ? Math.min(0.1, (t - letzt) / 1000) : 0.016;
            letzt = t;
            var bewegt = neu;
            neu = false;
            // 0.1.38: Daten kommen alle 250 ms; Zeitkonstante ~110 ms, damit der Wert vor dem nächsten Takt ankommt.
            var k = 1 - Math.exp(-dt * GLEITEN);
            for (var i = 0; i < GLEITEND.length; i++) {
                var n = GLEITEND[i], zv = ziel[n];
                if (!zahl(zv)) { if (anz[n] !== zv) { anz[n] = zv; bewegt = true; } continue; }
                if (!zahl(anz[n])) { anz[n] = zv; bewegt = true; continue; }
                var dif = zv - anz[n];
                if (Math.abs(dif) > 0.05) { anz[n] += dif * k; bewegt = true; } else if (dif !== 0) { anz[n] = zv; bewegt = true; }
            }
            var jetzt = opt.uhr ? opt.uhr() : new Date();
            var u = uhr(jetzt);
            if (u !== letzteUhr) { letzteUhr = u; bewegt = true; }
            if (bildGeladen) { bildGeladen = false; bewegt = true; }   // 0.1.44 (E1): Hintergrundbild ist da
            if (bewegt && t - letztesBild < MIN_BILD_MS) {
                neu = true;   // höchstens ~30 Bilder pro Sekunde; der Rest kommt im nächsten Bild
            } else if (bewegt) {
                letztesBild = t;
                groesse();
                c.setTransform(dpr, 0, 0, dpr, 0, 0);
                zeichne(c, w, h, anz, st, jetzt);
            }
            window.requestAnimationFrame(bild);
        }

        function setze(d) {
            if (!d) return;
            // 0.1.43.9 (T3): Das Kartenbild kommt nur bei Änderung mit; dazwischen gilt das letzte.
            if (d.karteBild && typeof d.karteBild === 'object') {
                if (typeof d.karteBild.src === 'string' && d.karteBild.src.indexOf('data:image/') === 0) karteSrc = d.karteBild.src;
                else d.karteBild.src = karteSrc;
            } else karteSrc = null;
            var schl = ['kmh', 'kw', 'soc', 'reichweiteKm', 'gang', 'aussenC', 'kmStand', 'navi', 'karteQuelle', 'karteBild',
                'reifen', 'verbrauch', 'limit', 'medien', 'warn', 'akkuTempC', 'fahrmodus', 'limitQuelle', 'blitzer', 'waechter',
                // P2: Seite des Designs „Zwilling“, Live-Steigung, Live-Umgebung (tacho-zwilling.js)
                'seite', 'steigung', 'umgebung'];
            for (var i = 0; i < schl.length; i++) {
                var n = schl[i];
                ziel[n] = d[n];
                if (GLEITEND.indexOf(n) < 0) anz[n] = d[n];
            }
            // 0.1.43.30: Vorschaubild der Wächter-Meldung kommt nur einmal (data-URL); dazwischen gilt das letzte.
            var wm = anz.waechter;
            if (wm && typeof wm === 'object') {
                if (typeof wm.bild === 'string' && wm.bild.indexOf('data:image/jpeg;base64,') === 0 && waechterBild.stand !== wm.stand) {
                    var im = new Image();
                    im.onload = function () { neu = true; };
                    im.src = wm.bild;
                    waechterBild = { stand: wm.stand, img: im };
                }
                delete wm.bild;
                if (waechterBild.stand === wm.stand) wm.img = waechterBild.img;
            } else waechterBild = { stand: '', img: null };
            if (d.design) anz.design = ziel.design = design(d.design);
            if (d.eigen !== undefined) {
                anz.eigen = geprueft(d.eigen);
                // 0.1.43.9 (F, B2): Kennung nur merken, wenn das Design hier wirklich angekommen und gültig ist
                eigenStand = anz.eigen && typeof d.eigenStand === 'string' ? d.eigenStand : '';
            }
            neu = true;
        }

        /**
         * 0.1.43.9 (F, B2): Was die Seite gerade zeigt, als Bestätigung für die Ansicht. eigenStand nur, solange das
         * eigene Design wirklich gezeichnet wird; app nur, wenn dabei ein App-Kasten sichtbar ist (nicht bei der
         * Leiste für Kamera/Video). Ohne Bestätigung schickt der Kern das Design erneut und legt keine App an.
         */
        function stand() {
            var e = anz.design === EIGEN ? anz.eigen : null, app = false, i;
            if (e && frei(e) && !anz.ansicht && e.elemente) {
                for (i = 0; i < e.elemente.length; i++) if (e.elemente[i] && e.elemente[i].typ === 'app') app = true;
            }
            return { design: anz.design, eigenStand: e ? eigenStand : '', app: app };
        }

        window.addEventListener('resize', function () { neu = true; });
        window.requestAnimationFrame(bild);
        return {
            setze: setze,
            stand: stand,
            design: function (dsg) { anz.design = ziel.design = design(dsg); neu = true; },
            /** 0.1.41 Live-Vorschau beim Gestalten: eigenes Design setzen (wird geprüft). */
            eigen: function (e) { anz.eigen = geprueft(e); anz.design = ziel.design = EIGEN; neu = true; },
            /** 0.1.43.28 Vorschau „3 Abschnitte“: Wahl {links, mitte, rechts} setzen (wird geprüft). */
            abschnitte: function (wahl) { anz.abschnitte = abschnitteDesign(wahl); anz.design = ziel.design = ABSCHNITTE; neu = true; },
            /** 0.1.42 Einhängestelle „Ansicht“ (T3): an = nur Leiste unten, Feld darüber frei. */
            ansicht: function (an) { anz.ansicht = !!an; neu = true; },
            /** Freies Feld {x, y, w, h} in CSS-Pixeln des Canvas (gilt, solange die Ansicht an ist). */
            ansichtBereich: function () {
                groesse();
                var kb = anz.design === EIGEN ? kameraBereich(anz.eigen, w, h) : null;   // v3: Bild nur im Kamera-Feld des Designs
                return kb || ansichtBereich(w, h);
            },
            jetztZeichnen: function () {
                for (var i = 0; i < GLEITEND.length; i++) anz[GLEITEND[i]] = ziel[GLEITEND[i]];
                groesse();
                c.setTransform(dpr, 0, 0, dpr, 0, 0);
                zeichne(c, w, h, anz, st, opt.uhr ? opt.uhr() : new Date());
            },
            stop: function () { lauf = false; }
        };
    }

    /** Beispieldaten: Stadtfahrt mit Anfahren, Rekuperation und Rechtskurve voraus. */
    function demo(s) {
        var p = (s % 40) / 40;
        var kmh = Math.max(0, Math.round(62 + 46 * Math.sin(p * TAU) + 8 * Math.sin(p * TAU * 3)));
        var kw = Math.round(28 + 70 * Math.cos(p * TAU) + 12 * Math.sin(p * TAU * 3));
        var dist = Math.round(420 - (s * 9) % 380);
        var sk = [];
        for (var i = 0; i <= 24; i++) {
            var y = i * 30, x = y > 260 ? Math.pow((y - 260) / 10, 1.55) : 0;
            sk.push(Math.round(x), y);
        }
        return {
            kmh: kmh, kw: kw, soc: 64, reichweiteKm: 287, gang: 'D', aussenC: 14, kmStand: 18342,
            // 0.1.43.28: Beispielwerte der neuen Elemente (Warnungen nur mit ?warn=1 in tacho-ansicht.html)
            reifen: [2.4, 2.4, 2.3, 2.4], verbrauch: { fahrt: 14.8, gleitend: 15.6, auto: 16.1 }, limit: 50,
            akkuTempC: 31, fahrmodus: 'normal',
            medien: { titel: 'Morgenlicht', interpret: 'Die Grazer Band' },
            // 0.1.43.30: Beispiel der Wächter-Meldung (ohne Bild; Hinweiszeile nur im Auto)
            waechter: { n: 2, abschreckung: 1, stand: 'demo', p: true, hinweis: false },
            navi: { typ: 10, distanzM: dist, restM: 12400, restS: 900, richtung: 'NO', kurs: 35, skizze: sk, strasse: 'Grazer Straße' },
            // 0.1.43.30: Beispiel für das Element „Blitzer“ (im Auto nur während einer echten Warnung)
            blitzer: { meter: 350, limit: 50 },
            // P2: Beispiel Live-Steigung und Live-Umgebung (Design „Zwilling“, Seiten umgebung/steigung)
            steigung: { prozent: 6 },
            umgebung: { an: true, status: 'live', objekte: [{ seite: 'front', quer: 0, zone: 'mittel', typ: 'auto' },
                { seite: 'rear', quer: 1, zone: 'nah', typ: 'auto' }, { seite: 'right', quer: -1, zone: 'fern', typ: 'person' }] },
            // Vorschau zeigt die Karte nur mit der Quelle, die auch im Auto gilt (T1)
            karteQuelle: window.PanoptesKartenquelle && typeof window.PanoptesKartenquelle.get === 'function'
                ? window.PanoptesKartenquelle.get() : 'keine'
        };
    }

    // 0.1.42: Bausteine für die Galerie-Designs (gleiche Zeichnung, gleiche Ruhe-Regeln)
    var HILFE = {
        TAU: TAU, COND: COND, SANS: SANS, clamp: clamp, zahl: zahl, tausender: tausender, entfernung: entfernung,
        dauer: dauer, uhr: uhr, text: text, ring: ring, nadel: nadel, pfeil: pfeil, akkuBalken: akkuBalken, rund: rund,
        mische: mische, hintergrund: hintergrund, kopfzeile: kopfzeile, fusszeile: fusszeile, mitte: mitte,
        routeSkizze: routeSkizze, kwSkala: kwSkala, ringKw: ringKw, ringTempo: ringTempo, karte: karteZeichnen,
        // 0.1.43.30: Tacho-Vorlagen (tacho-vorlagen.js) zeichnen ein geprüftes Design der Version 2
        frei: zeichneFrei,
        // 0.1.43.30 Navi im Tacho
        naviinfo: naviinfoZeichnen, blitzer: blitzerElement, limit: limitZeichnen, schriftFam: schriftFam,
        // P2: Wörter (Abschnitt tacho_bild) für das Design „Zwilling“
        wort: wort
    };

    window.PanoptesTacho = {
        // 0.1.43.30: Sprache und Wörter (Abschnitt "tacho_bild" der Sprachdatei) für alle Tacho-Bilder dieser Seite
        sprache: sprache,
        spracheJetzt: spracheJetzt,
        DESIGNS: DESIGNS.slice(),
        ARTEN: ARTEN_LISTE.slice(),
        arten: function (dsg) { return (ARTEN[dsg] || []).slice(); },
        registriere: registriere,
        ansichtBereich: ansichtBereich,
        thema: function (dsg) { return THEMEN[dsg] || null; },
        create: create,
        demo: demo,
        manoeverArt: manoeverArt,
        entfernung: entfernung,
        // 0.1.41 „Tacho gestalten“
        EIGEN: EIGEN,
        REGELN: E,
        vorlage: vorlage,
        standardEigen: standardEigen,
        pruefeEigen: pruefeEigen,
        kontrast: kontrast,
        // 0.1.44 (E1) freier Editor
        pruefeFrei: pruefeFrei,
        // 0.1.43.31 Hintergrund-Vorlagen
        hintergrundBilder: hintergrundBilder,
        hgVorlage: hgVorlage,
        // 0.1.43.28 (Punkt 3) „3 Abschnitte“ (Regeln wie TachoAbschnitte.java)
        ABSCHNITTE: ABSCHNITTE,
        ABSCHNITTE_WAHL: AB.WAHL.slice(),
        abschnittePruefen: abschnittePruefen,
        abschnitteFrei: abschnitteFrei,
        abschnitteDesign: abschnitteDesign,
        leerFrei: leerFrei,
        zuElementen: zuElementen,
        mischeHex: mischeHex,
        elementPruefen: elementPruefen,
        // v3 (05.12.2026): Braucht ein Design Version 3?
        istV3: function (e) { return istV3((e && e.elemente) || []) || !!(e && e.hintergrund && e.hintergrund.form); },
        imKombi: imKombi,
        // 0.1.43.9 (T2) App-Fenster: überdeckt der Kasten die Geschwindigkeit? (Editor warnt vor dem Speichern)
        // v3: Pflicht-Tempo (nur rund/zahl) und Kamera-Feld über der Geschwindigkeit (Editor warnt vor dem Speichern)
        istTempo: istTempo,
        kameraUeberTempo: function (e) {
            var el = (e && e.elemente) || [], a = null, i;
            for (i = 0; i < el.length; i++) if (el[i].typ === 'kamera') { a = el[i]; break; }
            if (!a) return false;
            for (i = 0; i < el.length; i++) if (istTempo(el[i]) && ueberlappt(a, el[i])) return true;
            return false;
        },
        kameraBereich: kameraBereich,
        appUeberTempo: function (e) {
            var el = e.elemente || [], a = null, i;
            for (i = 0; i < el.length; i++) if (el[i].typ === 'app') { a = el[i]; break; }
            if (!a) return false;
            for (i = 0; i < el.length; i++) if (istTempo(el[i]) && ueberlappt(a, el[i])) return true;
            return false;
        },
        /** Kontrast von Element i zur Fläche dahinter (wie beim Speichern); null bei reinen Formen. */
        kontrastElement: function (e, i) {
            var x = e.elemente[i];
            if (!x || !infoTyp(x.typ)) return null;
            var f = infoFelder(x), h = dahinter(e.elemente, i, e.hintergrund, !!e.bild), m = 21;
            for (var j = 0; j < f.length; j++) m = Math.min(m, minKontrast(x[f[j]], h));
            return m;
        }
    };
})();
