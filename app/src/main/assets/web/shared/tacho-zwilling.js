/**
 * Panoptes — Tacho-Design „Zwilling“ (P2, 06.12.2026). Zwei gleich geformte, gebogene Klammer-Skalen: links Tempo,
 * rechts Leistung (nach oben) und Rekuperation (nach unten ab der Null-Marke). In der Mitte wechselt die Seite:
 *   tacho    – Navi-Hinweis, Tempo groß, Auto von der Seite, Verbrauch / Strecke / Dauer
 *   umgebung – Live-Umgebung als Skizze von oben mit Zonen nah / mittel / fern (Lage geschätzt, nur Anzeige)
 *   steigung – Live-Steigung in % mit geneigtem Auto (Sensorwert des Autos)
 *   navi     – Routenskizze groß mit Abbiegepfeil
 * Oben zeigt eine Reiterleiste die Seiten; umgeschaltet wird im Kern (TachoSeiten: Web-Seite Display oder Regel auf
 * einer Lenkradtaste), das Fahrerdisplay hat keinen Touch.
 *
 * Eigene Gestaltung (Clean-Room): nur die Idee „symmetrische Skalen, Mitte mit Navi und Auto, Seiten-Reiter“ ist
 * angeregt; Formen, Farben, Texte und Zeichnung sind eigen.
 *
 * Regeln wie tacho-galerie.js: ruhig (kein Blinken, kein Pulsieren, keine eigene Animation), Text mindestens 4,5:1 zum
 * Hintergrund (Test), nur Canvas 2D, kein Netz, Tempo auf jeder Seite sichtbar. Wörter nur aus dem Abschnitt
 * „tacho_bild“ der Sprachdatei (H.wort). Laden NACH tacho-galerie.js und VOR tacho-vorlagen.js. ES5 (WebView 74).
 */
(function () {
    'use strict';
    var T = window.PanoptesTacho;
    if (!T || !T.registriere) return;

    var SEITEN = ['tacho', 'umgebung', 'steigung', 'navi'];
    var TEMPO_MAX = 160;
    var SEGMENTE = 26;

    // Gletscher (Tempo) und Lime/Gold (Leistung), Violett für Rekuperation; sehr dunkler, kühler Grund.
    var THEMA = {
        bg0: '#0A1016', bg1: '#020406', fg: '#EEF6FA', dim: '#8FA3B2', leise: '#24323D', spur: '#131C24',
        ring: '#36D6E8', ring2: '#B9F0FF', kraft: '#C6F432', kraft2: '#FFD23F', reku: '#B58CFF', warn: '#FFB547',
        glanz: 0, ziffer: '600', kursiv: false, stil: 'glatt'
    };

    function zahlText(H, v) { return H.zahl(v) ? String(Math.round(v)) : '–'; }
    function wort(H, k, sonst) { var s = H.wort ? H.wort(k) : ''; return s || sonst || ''; }
    function komma(v, n) { return (Math.round(v * Math.pow(10, n)) / Math.pow(10, n)).toFixed(n).replace('.', ','); }

    function seite(d) { return SEITEN.indexOf(d.seite) >= 0 ? d.seite : 'tacho'; }

    // ------------------------------------------------------------ Fläche

    function flaeche(c, w, h, th) {
        var g = c.createRadialGradient(w / 2, h * 0.55, 0, w / 2, h * 0.55, w * 0.55);
        g.addColorStop(0, th.bg0);
        g.addColorStop(1, th.bg1);
        c.fillStyle = g;
        c.fillRect(0, 0, w, h);
    }

    // ------------------------------------------------------------ Klammer-Skalen

    /**
     * Geometrie: beide Skalen liegen auf demselben Kreis um die Mitte (links und rechts je ein Bogen), so entsteht die
     * Klammerform „( )“. a = Anteil 0 (unten) … 1 (oben) → Punkt auf dem Bogen.
     */
    function bogen(w, h, u, links) {
        var cx = w / 2, cy = h * 0.54, r = Math.min(w * 0.44, u * 92), halb = Math.asin(Math.min(0.92, (u * 37) / r));
        return { cx: cx, cy: cy, r: r, halb: halb, links: links, band: u * 5.5 };
    }
    function winkel(b, a) {
        // Winkel wie in der Mathematik (y nach oben): links von unten (π + halb) nach oben (π − halb), rechts gespiegelt
        return b.links ? Math.PI + b.halb - a * 2 * b.halb : -b.halb + a * 2 * b.halb;
    }
    /** Punkt auf dem Bogen; dr > 0 nach außen, dr < 0 zur Mitte. */
    function punkt(b, a, dr) {
        var t = winkel(b, a), rr = b.r + (dr || 0);
        return { x: b.cx + Math.cos(t) * rr, y: b.cy - Math.sin(t) * rr };
    }
    function segment(c, b, a0, a1, farbe) {
        var p0 = punkt(b, a0, 0), p1 = punkt(b, a1, 0), q1 = punkt(b, a1, -b.band), q0 = punkt(b, a0, -b.band * 0.85);
        c.beginPath();
        c.moveTo(p0.x, p0.y);
        c.lineTo(p1.x, p1.y);
        c.lineTo(q1.x, q1.y);
        c.lineTo(q0.x, q0.y);
        c.closePath();
        c.fillStyle = farbe;
        c.fill();
    }
    /** Segmente: Hintergrund leise, gefüllt von an0 bis an1 mit Verlauf farbe0 → farbe1 (über die ganze Skala). */
    function skala(c, b, an0, an1, farbe0, farbe1, th, H) {
        var luecke = 0.28 / SEGMENTE, i;
        for (i = 0; i < SEGMENTE; i++) {
            var a0 = i / SEGMENTE, a1 = (i + 1) / SEGMENTE - luecke, mitte = (a0 + a1) / 2;
            var voll = mitte >= Math.min(an0, an1) && mitte <= Math.max(an0, an1);
            segment(c, b, a0, a1, voll ? H.mische(farbe0, farbe1, mitte) : th.spur);
        }
        // feine Außenlinie
        c.save();
        c.strokeStyle = th.leise;
        c.lineWidth = Math.max(1, b.band * 0.12);
        c.beginPath();
        for (i = 0; i <= 40; i++) {
            var p = punkt(b, i / 40, b.band * 0.45);
            if (i === 0) c.moveTo(p.x, p.y); else c.lineTo(p.x, p.y);
        }
        c.stroke();
        c.restore();
    }
    function marke(c, b, a, text, th, H, u, farbe) {
        var p = punkt(b, a, -b.band - u * 4.2);
        H.text(c, text, p.x, p.y, u * 3.8, farbe || th.dim, { familie: H.COND, gewicht: '600', ausrichtung: b.links ? 'left' : 'right' });
    }

    function tempoSkala(c, w, h, u, th, d, H) {
        var b = bogen(w, h, u, true), v = H.zahl(d.kmh) ? d.kmh : 0;
        skala(c, b, 0, H.clamp(v / TEMPO_MAX, 0, 1), th.ring, th.ring2, th, H);
        for (var z = 0; z <= TEMPO_MAX; z += 40) marke(c, b, z / TEMPO_MAX, String(z), th, H, u);
        // Tempolimit als feine Marke außen (nur belegter Wert)
        if (H.zahl(d.limit) && d.limit > 0 && d.limit <= TEMPO_MAX) {
            var a = d.limit / TEMPO_MAX, p0 = punkt(b, a, b.band * 0.2), p1 = punkt(b, a, b.band * 1.4);
            c.save();
            c.strokeStyle = th.warn;
            c.lineWidth = Math.max(2, u * 0.7);
            c.beginPath(); c.moveTo(p0.x, p0.y); c.lineTo(p1.x, p1.y); c.stroke();
            c.restore();
        }
    }

    /** Leistungs-Skala: Null-Marke bei 25 %, darüber Leistung (Lime → Gold), darunter Rekuperation (Violett). */
    function kraftSkala(c, w, h, u, th, d, st, H) {
        var b = bogen(w, h, u, false), max = H.kwSkala(st, d.kw), kw = H.zahl(d.kw) ? d.kw : 0, nullA = 0.25;
        var a = kw >= 0 ? nullA + (1 - nullA) * H.clamp(kw / max, 0, 1) : nullA - nullA * H.clamp(-kw / (max * 0.5), 0, 1);
        var luecke = 0.28 / SEGMENTE, i;
        for (i = 0; i < SEGMENTE; i++) {
            var a0 = i / SEGMENTE, a1 = (i + 1) / SEGMENTE - luecke, m = (a0 + a1) / 2, farbe = th.spur;
            if (kw >= 0 && m >= nullA && m <= a) farbe = H.mische(th.kraft, th.kraft2, (m - nullA) / (1 - nullA));
            if (kw < 0 && m <= nullA && m >= a) farbe = th.reku;
            segment(c, b, a0, a1, farbe);
        }
        var p = punkt(b, nullA, b.band * 0.2), q = punkt(b, nullA, -b.band * 1.2);
        c.save();
        c.strokeStyle = th.fg;
        c.lineWidth = Math.max(2, u * 0.5);
        c.beginPath(); c.moveTo(p.x, p.y); c.lineTo(q.x, q.y); c.stroke();
        c.restore();
        marke(c, b, nullA, '0', th, H, u, th.fg);
        marke(c, b, 1, String(max), th, H, u);
        marke(c, b, nullA + (1 - nullA) / 2, String(Math.round(max / 2)), th, H, u);
        marke(c, b, 0, '−' + Math.round(max * 0.5), th, H, u, th.reku);
    }

    // ------------------------------------------------------------ Reiter

    function reiterZeichen(c, art, x, y, g, farbe) {
        c.save();
        c.strokeStyle = farbe;
        c.fillStyle = farbe;
        c.lineWidth = Math.max(1.5, g * 0.12);
        c.lineCap = 'round';
        c.beginPath();
        if (art === 'tacho') {
            c.arc(x, y + g * 0.15, g * 0.45, Math.PI * 1.05, Math.PI * 1.95);
            c.moveTo(x, y + g * 0.15);
            c.lineTo(x + g * 0.25, y - g * 0.15);
            c.stroke();
        } else if (art === 'umgebung') {
            c.arc(x, y, g * 0.45, 0, Math.PI * 2);
            c.stroke();
            c.beginPath();
            c.arc(x, y, g * 0.15, 0, Math.PI * 2);
            c.fill();
        } else if (art === 'steigung') {
            c.moveTo(x - g * 0.5, y + g * 0.35);
            c.lineTo(x + g * 0.5, y + g * 0.35);
            c.lineTo(x + g * 0.5, y - g * 0.3);
            c.closePath();
            c.stroke();
        } else {
            c.moveTo(x, y - g * 0.5);
            c.lineTo(x + g * 0.38, y + g * 0.42);
            c.lineTo(x, y + g * 0.2);
            c.lineTo(x - g * 0.38, y + g * 0.42);
            c.closePath();
            c.fill();
        }
        c.restore();
    }
    function reiter(c, w, u, th, aktiv) {
        var abstand = u * 9, x0 = w / 2 - abstand * (SEITEN.length - 1) / 2, y = u * 5;
        for (var i = 0; i < SEITEN.length; i++) {
            var x = x0 + i * abstand, an = SEITEN[i] === aktiv;
            reiterZeichen(c, SEITEN[i], x, y, u * 3.6, an ? th.ring : th.dim);
            if (an) {
                c.save();
                c.fillStyle = th.ring;
                c.fillRect(x - u * 2.4, y + u * 3.2, u * 4.8, Math.max(2, u * 0.5));
                c.restore();
            }
        }
    }

    // ------------------------------------------------------------ Auto (eigene Zeichnung)

    var SEITENFORM = [[0.02, 0.78], [0.03, 0.42], [0.10, 0.30], [0.27, 0.06], [0.52, 0.02], [0.66, 0.08],
        [0.80, 0.36], [0.95, 0.46], [0.99, 0.62], [0.98, 0.80]];
    function autoSeite(c, x, y, b, th, H, spiegel) {
        var hh = b * 0.36, i;
        c.save();
        c.translate(x - b / 2, y - hh);
        if (spiegel) { c.translate(0, hh * 1.84); c.scale(1, -0.3); c.globalAlpha = 0.14; }
        var g = c.createLinearGradient(0, 0, 0, hh);
        g.addColorStop(0, H.mische(th.dim, th.bg0, 0.45));
        g.addColorStop(1, th.leise);
        c.beginPath();
        for (i = 0; i < SEITENFORM.length; i++) {
            var px = SEITENFORM[i][0] * b, py = SEITENFORM[i][1] * hh;
            if (i === 0) c.moveTo(px, py); else c.lineTo(px, py);
        }
        c.closePath();
        c.fillStyle = g;
        c.fill();
        c.strokeStyle = th.dim;
        c.lineWidth = Math.max(1, b * 0.006);
        c.stroke();
        // Fenster
        c.beginPath();
        c.moveTo(0.14 * b, 0.33 * hh); c.lineTo(0.29 * b, 0.12 * hh); c.lineTo(0.51 * b, 0.09 * hh);
        c.lineTo(0.62 * b, 0.13 * hh); c.lineTo(0.72 * b, 0.36 * hh); c.closePath();
        c.fillStyle = th.bg1;
        c.fill();
        // Räder
        for (i = 0; i < 2; i++) {
            var rx = (i === 0 ? 0.2 : 0.8) * b, ry = 0.8 * hh, rr = b * 0.085;
            c.beginPath(); c.arc(rx, ry, rr, 0, Math.PI * 2); c.fillStyle = th.bg1; c.fill();
            c.beginPath(); c.arc(rx, ry, rr * 0.55, 0, Math.PI * 2); c.strokeStyle = th.dim; c.stroke();
        }
        // Lichtkante vorne (statisch)
        c.fillStyle = th.ring;
        c.fillRect(0.9 * b, 0.47 * hh, 0.07 * b, Math.max(1.5, hh * 0.035));
        c.restore();
    }

    function autoOben(c, x, y, e, th, H) {
        var bw = e * 1.8, bl = e * 4;
        c.save();
        H.rund(c, x - bw / 2, y - bl / 2, bw, bl, e * 0.6);
        c.fillStyle = th.leise;
        c.fill();
        c.strokeStyle = th.dim;
        c.lineWidth = Math.max(1, e * 0.08);
        c.stroke();
        H.rund(c, x - bw * 0.38, y - bl * 0.22, bw * 0.76, bl * 0.18, e * 0.2);
        c.fillStyle = th.bg1;
        c.fill();
        c.restore();
    }

    // ------------------------------------------------------------ Leisten

    function fuss(c, w, h, u, th, d, jetzt, H) {
        var y = h - u * 4.5;
        H.text(c, H.uhr(jetzt), w * 0.30, y, u * 4.6, th.fg, { familie: H.COND, gewicht: '600' });
        var gaenge = ['P', 'R', 'N', 'D'], x0 = w / 2 - u * 7.5;
        for (var i = 0; i < gaenge.length; i++) {
            var an = d.gang === gaenge[i];
            H.text(c, gaenge[i], x0 + i * u * 5, y, an ? u * 6 : u * 4.2, an ? th.fg : th.dim, { familie: H.COND, gewicht: an ? '700' : '500' });
        }
        var modus = d.fahrmodus ? wort(H, 'm_' + d.fahrmodus, '') : '';
        if (modus) H.text(c, modus.toUpperCase(), w * 0.70, y, u * 4.2, th.ring, { familie: H.COND, gewicht: '700' });
        else if (H.zahl(d.aussenC)) H.text(c, d.aussenC + ' °C', w * 0.70, y, u * 4.2, th.dim, { familie: H.COND, gewicht: '600' });
    }

    /** Akku und Reichweite links innen, kW und Außentemperatur rechts innen. */
    function seitenwerte(c, w, h, u, th, d, H) {
        var y = h * 0.78, xl = w / 2 - u * 60, xr = w / 2 + u * 60, bw = u * 14;
        var soc = H.zahl(d.soc) ? d.soc : null;
        H.text(c, soc === null ? '– %' : Math.round(soc) + ' %', xl, y - u * 4, u * 4.4, soc !== null && soc <= 15 ? th.warn : th.fg,
            { familie: H.COND, gewicht: '700', ausrichtung: 'left' });
        H.rund(c, xl, y, bw, u * 1.6, u * 0.8);
        c.fillStyle = th.spur;
        c.fill();
        if (soc !== null) {
            H.rund(c, xl, y, Math.max(u * 1.6, bw * soc / 100), u * 1.6, u * 0.8);
            c.fillStyle = soc <= 15 ? th.warn : th.ring;
            c.fill();
        }
        H.text(c, H.zahl(d.reichweiteKm) ? Math.round(d.reichweiteKm) + ' km' : '– km', xl, y + u * 4.5, u * 4, th.dim,
            { familie: H.COND, gewicht: '600', ausrichtung: 'left' });
        var kw = H.zahl(d.kw) ? d.kw : null;
        H.text(c, (kw === null ? '–' : (kw < -0.5 ? '−' : '') + Math.round(Math.abs(kw))) + ' kW', xr, y - u * 4, u * 4.4,
            kw !== null && kw < -0.5 ? th.reku : th.fg, { familie: H.COND, gewicht: '700', ausrichtung: 'right' });
        // Außentemperatur hier nur, wenn die Fußzeile den Fahrmodus zeigt (sonst steht sie dort)
        if (H.zahl(d.aussenC) && d.fahrmodus && wort(H, 'm_' + d.fahrmodus, '')) H.text(c, d.aussenC + ' °C', xr, y + u * 4.5, u * 4, th.dim, { familie: H.COND, gewicht: '600', ausrichtung: 'right' });
    }

    function tempoKlein(c, w, u, th, d, H) {
        H.text(c, zahlText(H, d.kmh), w / 2 - u * 1, u * 14, u * 9, th.fg, { familie: H.COND, gewicht: '700', ausrichtung: 'right' });
        H.text(c, 'km/h', w / 2 + u * 1, u * 15.2, u * 3.4, th.dim, { familie: H.COND, ausrichtung: 'left' });
    }

    // ------------------------------------------------------------ Seiten

    function seiteTacho(c, w, h, u, th, d, H) {
        var cx = w / 2;
        if (d.navi) {
            var s = H.entfernung(d.navi.distanzM) + (d.navi.strasse ? ' · ' + String(d.navi.strasse).slice(0, 28) : '');
            H.pfeil(c, cx - u * 20, u * 15, u * 6, d.navi.typ, th.ring, false);
            H.text(c, s, cx - u * 15.5, u * 15, u * 4, th.fg, { familie: H.COND, gewicht: '600', ausrichtung: 'left' });
        }
        H.text(c, zahlText(H, d.kmh), cx, u * 33, u * 22, th.fg, { familie: H.COND, gewicht: '300' });
        H.text(c, 'km/h', cx, u * 46, u * 3.6, th.dim, { familie: H.COND, gewicht: '600' });
        autoSeite(c, cx, u * 69, u * 50, th, H, false);
        autoSeite(c, cx, u * 69, u * 50, th, H, true);
        // Fahrtwerte: Verbrauch, Strecke (Rest der Route), Dauer (Rest der Route)
        var vb = d.verbrauch && H.zahl(d.verbrauch.fahrt) ? komma(d.verbrauch.fahrt, 1) : '–';
        var rest = d.navi && H.zahl(d.navi.restM) ? H.entfernung(d.navi.restM) : '–';
        var dauer = d.navi && H.zahl(d.navi.restS) ? H.dauer(d.navi.restS) : '–';
        var spalten = [[wort(H, 'w_verbrauch', 'kWh/100'), vb], [wort(H, 'p2_strecke', ''), rest], [wort(H, 'p2_dauer', ''), dauer]];
        for (var i = 0; i < 3; i++) {
            var x = cx + (i - 1) * u * 17;
            H.text(c, spalten[i][0].toUpperCase(), x, u * 80, u * 2.7, th.dim, { familie: H.COND, gewicht: '600' });
            H.text(c, spalten[i][1], x, u * 85, u * 4.2, th.fg, { familie: H.COND, gewicht: '600' });
        }
    }

    /** Fahrzeugsicht wie die Launcher-Kachel: vorne Bild-links = Auto-links, hinten gespiegelt, Seiten quer zur Fahrt. */
    function lage(o) {
        var ab = o.zone === 'nah' ? 1.2 : o.zone === 'mittel' ? 2.6 : 4.0, q = (o.quer || 0) * 1.4;
        if (o.seite === 'front') return [q, -2 - ab];
        if (o.seite === 'rear') return [-q, 2 + ab];
        if (o.seite === 'right') return [0.9 + ab, q];
        return [-0.9 - ab, -q];
    }
    function objekt(c, typ, x, y, e, farbe) {
        c.save();
        c.fillStyle = farbe;
        c.beginPath();
        if (typ === 'person') c.arc(x, y, e * 0.35, 0, Math.PI * 2);
        else if (typ === 'rad') { c.moveTo(x, y - e * 0.45); c.lineTo(x + e * 0.3, y); c.lineTo(x, y + e * 0.45); c.lineTo(x - e * 0.3, y); c.closePath(); }
        else if (typ === 'lkw') c.rect(x - e * 0.45, y - e * 0.9, e * 0.9, e * 1.8);
        else c.rect(x - e * 0.4, y - e * 0.65, e * 0.8, e * 1.3);
        c.fill();
        c.restore();
    }
    function seiteUmgebung(c, w, h, u, th, d, H) {
        tempoKlein(c, w, u, th, d, H);
        var cx = w / 2, cy = u * 53, e = u * 4.8, i;
        var zonen = [['p2_nah', 1.2], ['p2_mittel', 2.6], ['p2_fern', 4.0]];
        c.save();
        c.strokeStyle = th.leise;
        c.lineWidth = Math.max(1, u * 0.3);
        for (i = 0; i < zonen.length; i++) {
            var ab = zonen[i][1] + 0.6;
            H.rund(c, cx - (0.9 + ab) * e, cy - (2 + ab) * e, (1.8 + 2 * ab) * e, (4 + 2 * ab) * e, ab * e);
            c.stroke();
            H.text(c, wort(H, zonen[i][0], ''), cx + (0.9 + ab) * e - u * 1, cy - (2 + ab) * e + u * 2.5, u * 2.6, th.dim,
                { familie: H.COND, ausrichtung: 'right' });
        }
        c.restore();
        autoOben(c, cx, cy, e, th, H);
        var umg = d.umgebung || {}, st = umg.status || 'aus', liste = umg.objekte || [];
        if (st === 'live' || st === 'verzoegert') {
            for (i = 0; i < liste.length && i < 24; i++) {
                var o = liste[i], p = lage(o);
                var farbe = o.zone === 'nah' ? th.warn : o.zone === 'mittel' ? th.fg : th.dim;
                objekt(c, o.typ, cx + p[0] * e, cy + p[1] * e, e, farbe);
            }
            H.text(c, wort(H, 'p2_umg_geschaetzt', ''), cx, u * 88, u * 3, th.dim, { familie: H.COND });
        } else {
            var k = st === 'aus' ? 'p2_umg_aus' : st === 'startet' ? 'p2_umg_start'
                : st === 'warm' || st === 'leistung' || st === 'modell' ? 'p2_umg_pause' : 'p2_umg_keine';
            H.text(c, wort(H, k, ''), cx, u * 88, u * 3.6, th.fg, { familie: H.COND, gewicht: '600' });
        }
    }

    function seiteSteigung(c, w, h, u, th, d, H) {
        tempoKlein(c, w, u, th, d, H);
        var cx = w / 2, p = d.steigung && H.zahl(d.steigung.prozent) ? d.steigung.prozent : null;
        if (p === null) {
            H.text(c, wort(H, 'p2_kein_wert', '–'), cx, u * 50, u * 6, th.dim, { familie: H.COND, gewicht: '600' });
            return;
        }
        // Neigung der Zeichnung = echte Neigung (zur besseren Sichtbarkeit doppelt, höchstens 25°); die Zahl ist der Wert.
        var grad = H.clamp(Math.atan(p / 100) * 2, -0.44, 0.44);
        c.save();
        c.translate(cx, u * 60);
        c.rotate(-grad);
        c.strokeStyle = th.dim;
        c.lineWidth = Math.max(2, u * 0.5);
        c.beginPath(); c.moveTo(-u * 34, u * 1.8); c.lineTo(u * 34, u * 1.8); c.stroke();
        autoSeite(c, 0, u * 1.2, u * 36, th, H, false);
        c.restore();
        var text = (p > 0 ? '+' : p < 0 ? '−' : '') + Math.abs(p) + ' %';
        var art = Math.abs(p) < 1 ? 'p2_eben' : p > 0 ? 'p2_steigung' : 'p2_gefaelle';
        H.text(c, text, cx, u * 32, u * 11, Math.abs(p) >= 10 ? th.warn : th.fg, { familie: H.COND, gewicht: '600' });
        H.text(c, wort(H, art, ''), cx, u * 76, u * 4, th.fg, { familie: H.COND, gewicht: '600' });
        H.text(c, wort(H, 'p2_sensor', ''), cx, u * 82, u * 2.8, th.dim, { familie: H.COND });
    }

    function seiteNavi(c, w, h, u, th, d, H) {
        tempoKlein(c, w, u, th, d, H);
        var cx = w / 2;
        if (!d.navi) {
            H.text(c, wort(H, 'keine_route', '–'), cx, u * 52, u * 5, th.dim, { familie: H.COND, gewicht: '600' });
            return;
        }
        var bw = u * 56, bh = u * 52;
        // Die Skizze zeichnet Pfeil, Entfernung und Rest selbst; darunter nur die Straße
        H.routeSkizze(c, cx - bw / 2, u * 24, bw, bh, u, th, d);
        if (d.navi.strasse) H.text(c, String(d.navi.strasse).slice(0, 30), cx, u * 83, u * 4, th.fg, { familie: H.COND, gewicht: '600' });
    }

    T.registriere('zwilling', {
        arten: ['digital', 'navi'], zeiger: 'balken', schrift: 'schmal',
        thema: THEMA,
        zeichne: function (c, w, h, u, th, d, st, jetzt, H) {
            flaeche(c, w, h, th);
            var s = seite(d);
            tempoSkala(c, w, h, u, th, d, H);
            kraftSkala(c, w, h, u, th, d, st, H);
            reiter(c, w, u, th, s);
            seitenwerte(c, w, h, u, th, d, H);
            if (s === 'umgebung') seiteUmgebung(c, w, h, u, th, d, H);
            else if (s === 'steigung') seiteSteigung(c, w, h, u, th, d, H);
            else if (s === 'navi') seiteNavi(c, w, h, u, th, d, H);
            else seiteTacho(c, w, h, u, th, d, H);
            fuss(c, w, h, u, th, d, jetzt, H);
        }
    });
    T.ZWILLING_SEITEN = SEITEN.slice();
})();
