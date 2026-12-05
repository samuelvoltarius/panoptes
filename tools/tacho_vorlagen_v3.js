#!/usr/bin/env node
/*
 * Tacho-Vorlagen in Format Version 3 (05.12.2026): dieselben 12 Designs wie tacho-vorlagen.js, aber mit den Elementen
 * aus TACHO_FORMAT_V3: Skalenzahlen und Farbzone, Segment-Balken, Symbole, kurze Beschriftungen (feste Wörter in der
 * Sprache des Geräts), Akku-Temperatur, Fahrmodus, Kacheln mit Rand. Eigene Gestaltung, nichts aus anderen Apps.
 *
 *   node tools/tacho_vorlagen_v3.js --renderer <tacho-designs.js mit v3>           schreibt docs/tacho-vorlagen/v3/
 *   node tools/tacho_vorlagen_v3.js --renderer <…> --pruef                         prüft nur
 *   node tools/tacho_vorlagen_v3.js --renderer <…> --seite <datei.html>            Vorschauseite (?d=<name>) für Bilder
 *
 * Ohne --renderer wird der Renderer der App genommen; der kann v3 erst nach der v3-Integration (sonst Abbruch).
 *
 * Prüfregeln je Vorlage:
 *   R1 pruefeFrei ohne Warnung und ohne Änderung; Ergebnis ist version 3.
 *   R2 Tempo genau einmal (Zahl oder Rundinstrument) und groß: Zahl ≥ 250 × 170, Instrument ≥ 300 × 300.
 *   R3 Tempo ≥ 7 : 1 zur Fläche dahinter (Sonne und Nacht), alles andere mit Information ≥ 4,5 : 1.
 *   R4 Keine Ablenkung: kein Bild, kein App-Fenster, kein Kamera-Feld, keine Medienzeile; höchstens 12 Werte
 *      (ohne Beschriftung und Symbol), höchstens 12 Beschriftungen, höchstens 8 Symbole.
 *   R5 Nichts mit Information überdeckt etwas anderes mit Information (Karte ausgenommen).
 *   R6 Gang immer da; jede Vorlage anders zusammengesetzt.
 */
'use strict';
var fs = require('fs');
var path = require('path');
var vm = require('vm');

var BASIS = path.join(__dirname, '..');
var WEB = path.join(BASIS, 'app', 'src', 'main', 'assets', 'web');
var ZIEL = path.join(BASIS, 'docs', 'tacho-vorlagen', 'v3');
var GALERIE = path.join(WEB, 'shared', 'tacho-vorlagen.js');

function mit(e, o) { if (o) for (var k in o) if (o.hasOwnProperty(k)) e[k] = o[k]; return e; }
function el(typ, x, y, b, h, farbe, o) { return mit({ typ: typ, x: x, y: y, b: b, h: h, farbe: farbe }, o); }
function z(wert, x, y, b, h, farbe, o) { return el('zahl', x, y, b, h, farbe, mit({ wert: wert, schrift: 'schmal', ausrichtung: 'mitte' }, o)); }
function w(wort, x, y, b, h, farbe, o) { return el('text', x, y, b, h, farbe, mit({ wort: wort, schrift: 'schmal', ausrichtung: 'links' }, o)); }
function sym(zeichen, x, y, g, farbe, o) { return el('symbol', x, y, g, g, farbe, mit({ zeichen: zeichen, form: 'frei', rahmen: 0, akzent: farbe }, o)); }
function seg(wert, x, y, b, h, farbe, akzent, o) {
    return el('segmente', x, y, b, h, farbe, mit({ wert: wert, anzahl: 12, richtung: 'waagrecht', luecke: 25, akzent: akzent }, o));
}
function kachel(x, y, b, h, f, ecken, rand, rf) {
    var k = el('flaeche', x, y, b, h, f, { ecken: ecken || 0 });
    if (rand) { k.rand = rand; k.randfarbe = rf; }
    return k;
}
function schraeg(k, g) { k.schraeg = g; return k; }
function scheibe(x, y, d, f) { return el('flaeche', x, y, d, d, f, { ecken: 100 }); }
function luenette(x, y, d, f, dicke) { return el('ring', x, y, d, d, f, { dicke: dicke }); }
function linie(x, y, b, h, f, dicke) { return el('linie', x, y, b, h, f, { dicke: dicke }); }
function verlauf(a, b) { return { art: 'verlauf', farbe: a, farbe2: b, richtung: 'senkrecht' }; }
function kombiForm(h) { h.form = 'kombi'; return h; }
function farbe(a) { return { art: 'farbe', farbe: a, farbe2: a, richtung: 'senkrecht' }; }

var VORLAGEN = [
    { name: 'klassik', hintergrund: kombiForm(verlauf('#1C1A17', '#0B0B0A')), elemente: [
        el('verlauf', 0, 0, 1000, 70, '#26231F', { farbe2: '#1C1A17', richtung: 'senkrecht' }),
        scheibe(20, 85, 285, '#151412'), luenette(20, 85, 285, '#5E574E', 5),
        scheibe(315, 20, 370, '#151412'), luenette(315, 20, 370, '#6E665B', 6),
        scheibe(690, 95, 270, '#151412'), luenette(690, 95, 270, '#5E574E', 5),
        linie(30, 384, 940, 6, '#2E2A25', 2),
        el('rund', 20, 85, 285, 285, '#EDE6D6', { wert: 'leistung', form: 'nadel', min: -40, max: 160, drehung: 0, akzent: '#E8792B', schrift: 'normal', zahlen: true, zone: 120, zonenfarbe: '#F0603A', stil: 'metall', striche: 'fein' }),
        el('rund', 315, 20, 370, 370, '#F7F1E5', { wert: 'tempo', form: 'nadel', min: 0, max: 200, drehung: 0, akzent: '#E8792B', schrift: 'normal', zahlen: true, zone: 130, zonenfarbe: '#F0603A', stil: 'metall', striche: 'fein', leuchten: 1 }),
        el('rund', 690, 95, 270, 270, '#EDE6D6', { wert: 'akku', form: 'nadel', min: 0, max: 100, drehung: 0, akzent: '#7FC8A9', schrift: 'normal', zahlen: true, stil: 'metall', striche: 'fein' }),
        el('uhr', 30, 14, 170, 48, '#D2CABB', { schrift: 'normal', ausrichtung: 'links' }),
        z('aussen', 800, 14, 170, 48, '#D2CABB', { schrift: 'normal', ausrichtung: 'rechts' }),
        w('reichweite', 30, 404, 120, 26, '#A9A194', { schrift: 'normal' }),
        z('reichweite', 162, 394, 140, 50, '#E2DACB', { schrift: 'normal', ausrichtung: 'links' }),
        el('gang', 440, 394, 120, 52, '#F0A060', { schrift: 'normal', ausrichtung: 'mitte' }),
        el('modus', 575, 404, 120, 30, '#A9A194', { schrift: 'normal', ausrichtung: 'links' }),
        w('kmstand', 700, 404, 100, 26, '#A9A194', { schrift: 'normal', ausrichtung: 'rechts' }),
        z('kmstand', 805, 394, 165, 50, '#C9C1B2', { schrift: 'normal', ausrichtung: 'rechts' })
    ] },
    { name: 'sprint', hintergrund: kombiForm(farbe('#0A0A0C')), elemente: [
        
        schraeg(kachel(40, 30, 250, 400, '#111115', 0, 2, '#8A1A10'), 6), schraeg(kachel(710, 30, 250, 400, '#111115', 0, 2, '#8A1A10'), -6),
        scheibe(320, 50, 360, '#111115'), luenette(310, 40, 380, '#2C2C34', 4),
        el('rund', 310, 40, 380, 380, '#FFFFFF', { wert: 'tempo', form: 'ring', min: 0, max: 200, drehung: 0, akzent: '#FFB020', akzent2: '#FF2A1A', schrift: 'sport', zahlen: true, zone: 160, zonenfarbe: '#FF4B3A', stil: 'metall', striche: 'fein', leuchten: 2 }),
        w('leistung', 40, 34, 200, 26, '#FF8A7A'),
        z('leistung', 40, 64, 234, 96, '#FFFFFF', { schrift: 'sport', ausrichtung: 'links' }),
        seg('leistung', 40, 170, 234, 40, '#3A3A44', '#FFB020', { akzent2: '#FF3B2A', min: 0, max: 150, anzahl: 12, luecke: 30, leuchten: 1 }),
        w('reichweite', 40, 236, 200, 26, '#FF8A7A'),
        z('reichweite', 40, 266, 234, 76, '#FFFFFF', { schrift: 'sport', ausrichtung: 'links' }),
        el('uhr', 40, 370, 234, 56, '#C8C8D0', { ausrichtung: 'links' }),
        el('gang', 730, 34, 110, 120, '#FFD400', { ausrichtung: 'links', schrift: 'sport', leuchten: 1 }),
        el('modus', 846, 74, 116, 44, '#FFFFFF', { ausrichtung: 'rechts' }),
        w('akku', 730, 170, 120, 26, '#FF8A7A'),
        z('akku', 850, 160, 112, 46, '#FFFFFF', { schrift: 'sport', ausrichtung: 'rechts' }),
        seg('akku', 730, 214, 232, 30, '#3A3A44', '#34E07A', { anzahl: 10, luecke: 30, min: 0, max: 100, leuchten: 1 }),
        el('limit', 730, 318, 110, 110, '#FFFFFF', { schrift: 'schmal' }),
        sym('akkutemp', 850, 270, 40, '#FF8A7A'),
        z('akkutemp', 850, 318, 112, 60, '#FFFFFF', { schrift: 'sport', ausrichtung: 'rechts' })
    ] },
    { name: 'mitternacht', hintergrund: farbe('#000000'), elemente: [
        luenette(445, 25, 110, '#24190E', 2),
        z('tempo', 290, 90, 420, 240, '#D9963F', { leuchten: 1 }),
        el('gang', 450, 30, 100, 56, '#B57E3A', { ausrichtung: 'mitte' }),
        seg('leistung', 380, 338, 240, 8, '#3A2A18', '#B57E3A', { anzahl: 20, luecke: 40, min: 0, max: 120 }),
        sym('akku', 300, 368, 40, '#B57E3A'),
        z('akku', 345, 360, 140, 56, '#B57E3A', { ausrichtung: 'links' }),
        sym('navi', 520, 368, 40, '#B57E3A'),
        z('reichweite', 565, 360, 160, 56, '#B57E3A', { ausrichtung: 'links' })
    ] },
    { name: 'effizienz', hintergrund: verlauf('#0C1C15', '#06100C'), elemente: [
        kachel(20, 20, 350, 260, '#0F2219', 14, 2, '#2A6A4C'), kachel(690, 20, 290, 260, '#0F2219', 14, 2, '#2A6A4C'),
        kachel(20, 284, 960, 150, '#0D1E16', 14, 2, '#2A6A4C'),
        sym('blatt', 36, 32, 40, '#5EE3A1'),
        w('verbrauch', 84, 38, 260, 28, '#9BE8BA'),
        el('verbrauch', 30, 76, 330, 196, '#E2F6EA', { schrift: 'normal', ausrichtung: 'mitte', art: 'beide' }),
        z('tempo', 380, 40, 300, 210, '#FFFFFF', { schrift: 'normal' }),
        w('reichweite', 706, 34, 260, 28, '#9BE8BA', { ausrichtung: 'rechts' }),
        z('reichweite', 700, 66, 270, 110, '#9BE8BA', { schrift: 'normal', ausrichtung: 'rechts' }),
        el('modus', 706, 196, 130, 56, '#5EE3A1', { schrift: 'normal', ausrichtung: 'links' }),
        el('gang', 840, 186, 130, 74, '#E2F6EA', { schrift: 'normal', ausrichtung: 'rechts' }),
        w('rekuperation', 40, 296, 300, 26, '#5EE3A1'),
        w('leistung', 660, 296, 300, 26, '#9BE8BA', { ausrichtung: 'rechts' }),
        el('balken', 40, 328, 920, 30, '#4E7A64', { wert: 'leistung', richtung: 'waagrecht', min: -60, max: 120, akzent: '#5EE3A1', leuchten: 1 }),
        sym('akku', 40, 372, 44, '#E2F6EA'),
        z('akku', 90, 366, 180, 60, '#E2F6EA', { schrift: 'normal', ausrichtung: 'links' }),
        z('leistung', 400, 364, 200, 64, '#E2F6EA', { schrift: 'normal' }),
        el('uhr', 750, 366, 200, 60, '#B5D9C4', { schrift: 'normal', ausrichtung: 'rechts' })
    ] },
    { name: 'kartenblick', hintergrund: farbe('#0C1118'), elemente: [
        kachel(0, 0, 266, 450, '#111822'), linie(266, 20, 4, 410, '#24364A', 2),
        kachel(6, 62, 258, 176, '#16202C', 12, 2, '#2F4C6A'),
        el('uhr', 10, 10, 140, 48, '#C9D3DE', { ausrichtung: 'links' }),
        el('gang', 160, 10, 100, 48, '#FFFFFF', { ausrichtung: 'rechts' }),
        z('tempo', 10, 62, 250, 172, '#FFFFFF'),
        sym('akku', 14, 246, 30, '#C9D3DE'),
        seg('akku', 52, 252, 140, 18, '#3A4656', '#35D0E6', { anzahl: 10, luecke: 30, min: 0, max: 100 }),
        z('akku', 196, 242, 64, 36, '#C9D3DE', { ausrichtung: 'rechts' }),
        el('navi', 10, 286, 250, 160, '#FFFFFF', { schrift: 'schmal', leuchten: 1 }),
        el('karte', 272, 14, 714, 422, '#FFFFFF', { blick: 'fahrt', rahmen: 3, akzent: '#35D0E6' }),
        el('limit', 886, 28, 86, 86, '#FFFFFF', { schrift: 'schmal' })
    ] },
    { name: 'reise', hintergrund: kombiForm(verlauf('#111A28', '#070B12')), elemente: [
        el('verlauf', 0, 0, 1000, 72, '#1A2638', { farbe2: '#111A28', richtung: 'senkrecht' }), linie(0, 70, 1000, 4, '#2A3C55', 2),
        scheibe(24, 80, 260, '#0C1320'), luenette(24, 80, 260, '#2F4766', 3),
        kachel(700, 80, 290, 190, '#0E1626', 14, 2, '#2F4766'), linie(24, 340, 952, 4, '#22324A', 2),
        sym('uhr', 24, 22, 32, '#C3D0E0'),
        el('uhr', 62, 14, 170, 50, '#C3D0E0', { schrift: 'normal', ausrichtung: 'links' }),
        el('gang', 440, 14, 100, 50, '#FFFFFF', { schrift: 'normal', ausrichtung: 'mitte' }),
        el('modus', 550, 22, 140, 34, '#6FD3FF', { schrift: 'normal', ausrichtung: 'links' }),
        sym('thermometer', 760, 22, 32, '#C3D0E0'),
        z('aussen', 800, 14, 176, 50, '#C3D0E0', { schrift: 'normal', ausrichtung: 'rechts' }),
        el('rund', 24, 80, 260, 260, '#EAF0F8', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#3DD6A0', akzent2: '#6FD3FF', schrift: 'normal', zahlen: true, stil: 'metall', striche: 'fein', leuchten: 1 }),
        z('tempo', 310, 78, 380, 210, '#FFFFFF', { schrift: 'normal' }),
        w('reichweite', 310, 300, 160, 28, '#9FD8FF', { schrift: 'normal', ausrichtung: 'rechts' }),
        z('reichweite', 480, 288, 210, 50, '#9FD8FF', { schrift: 'normal', ausrichtung: 'links' }),
        el('limit', 710, 92, 110, 110, '#FFFFFF', { schrift: 'normal' }),
        el('navi', 830, 86, 150, 176, '#FFFFFF', { schrift: 'normal' }),
        sym('blatt', 24, 372, 40, '#5EE3A1'),
        el('verbrauch', 70, 350, 250, 96, '#C3D0E0', { schrift: 'normal', ausrichtung: 'mitte', art: 'gleitend' }),
        sym('akkutemp', 360, 372, 40, '#C3D0E0'),
        z('akkutemp', 405, 362, 160, 60, '#C3D0E0', { schrift: 'normal', ausrichtung: 'links' }),
        w('kmstand', 700, 358, 276, 24, '#A9B6C6', { schrift: 'normal', ausrichtung: 'rechts' }),
        z('kmstand', 700, 388, 276, 48, '#A9B6C6', { schrift: 'normal', ausrichtung: 'rechts' })
    ] },
    { name: 'lcd', hintergrund: verlauf('#C2D2AE', '#ADC096'), elemente: [
        kachel(6, 6, 988, 438, '#8EA27A', 10), kachel(12, 12, 976, 426, '#B8C9A2', 6),
        linie(40, 300, 920, 6, '#7D8E6A', 3),
        el('uhr', 40, 24, 200, 56, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
        el('modus', 560, 26, 200, 40, '#16210F', { schrift: 'breit', ausrichtung: 'rechts' }),
        el('gang', 780, 24, 180, 64, '#16210F', { schrift: 'breit', ausrichtung: 'rechts' }),
        z('tempo', 240, 70, 520, 230, '#0E160A', { schrift: 'breit' }),
        w('akku', 40, 312, 120, 24, '#2A3820', { schrift: 'breit' }),
        seg('akku', 40, 340, 460, 30, '#6E805C', '#1E2A16', { anzahl: 20, luecke: 30, min: 0, max: 100 }),
        z('akku', 520, 326, 140, 50, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
        w('reichweite', 720, 312, 240, 24, '#2A3820', { schrift: 'breit', ausrichtung: 'rechts' }),
        z('reichweite', 760, 336, 200, 50, '#16210F', { schrift: 'breit', ausrichtung: 'rechts' }),
        w('leistung', 40, 400, 130, 24, '#2A3820', { schrift: 'breit' }),
        z('leistung', 175, 388, 170, 46, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
        w('kmstand', 520, 400, 180, 24, '#2A3820', { schrift: 'breit', ausrichtung: 'rechts' }),
        z('kmstand', 710, 390, 250, 44, '#2A3820', { schrift: 'breit', ausrichtung: 'rechts' })
    ] },
    { name: 'familie', hintergrund: farbe('#13202E'), elemente: [
        kachel(20, 20, 600, 410, '#1F344A', 22, 3, '#5AA9E6'),
        kachel(640, 20, 340, 200, '#1F4A3C', 30, 3, '#5FD39A'),
        kachel(640, 230, 340, 200, '#4A3524', 30, 3, '#F2A65A'),
        sym('tacho', 50, 40, 44, '#E1EAF2'),
        w('tempo', 102, 48, 220, 30, '#E1EAF2', { schrift: 'normal' }),
        z('tempo', 50, 86, 540, 250, '#FFFFFF', { schrift: 'normal' }),
        el('uhr', 50, 346, 250, 66, '#E1EAF2', { schrift: 'normal', ausrichtung: 'links' }),
        el('gang', 400, 346, 190, 66, '#FFD27A', { schrift: 'normal', ausrichtung: 'rechts' }),
        sym('akku', 664, 36, 44, '#FFFFFF'),
        w('akku', 716, 44, 230, 30, '#D8F2E6', { schrift: 'normal' }),
        z('akku', 660, 86, 300, 120, '#FFFFFF', { schrift: 'normal' }),
        sym('auto', 664, 246, 44, '#FFFFFF'),
        w('reichweite', 716, 254, 240, 30, '#F7E2CC', { schrift: 'normal' }),
        z('reichweite', 660, 296, 300, 120, '#FFFFFF', { schrift: 'normal' })
    ] },
    { name: 'deutlich', hintergrund: farbe('#000000'), elemente: [
        linie(680, 30, 8, 390, '#FFFFFF', 6),
        z('tempo', 20, 30, 640, 330, '#FFE500', { schrift: 'breit' }),
        el('limit', 740, 24, 200, 190, '#FFFFFF', { schrift: 'breit' }),
        sym('akku', 706, 248, 56, '#FFFFFF'),
        z('akku', 770, 228, 210, 100, '#FFFFFF', { schrift: 'breit' }),
        w('reichweite', 706, 340, 274, 30, '#FFFFFF', { schrift: 'breit' }),
        z('reichweite', 706, 372, 274, 70, '#FFFFFF', { schrift: 'breit' }),
        el('gang', 20, 366, 220, 76, '#FFFFFF', { schrift: 'breit', ausrichtung: 'links' }),
        el('modus', 260, 380, 300, 50, '#FFE500', { schrift: 'breit', ausrichtung: 'links' })
    ] },
    { name: 'winter', hintergrund: verlauf('#0F2436', '#071420'), elemente: [
        kachel(14, 140, 290, 300, '#0D2032', 16, 2, '#3B6E94'), kachel(310, 280, 380, 160, '#0D2032', 16, 2, '#3B6E94'),
        scheibe(716, 24, 260, '#0A1B2A'), luenette(716, 24, 260, '#3B6E94', 3),
        sym('thermometer', 24, 32, 56, '#BFE6FF'),
        z('aussen', 86, 16, 214, 106, '#BFE6FF', { schrift: 'normal', ausrichtung: 'links' }),
        w('reifendruck', 24, 150, 270, 26, '#BFE6FF', { schrift: 'normal', ausrichtung: 'mitte' }),
        el('reifen', 24, 178, 270, 256, '#E6F4FF', { schrift: 'normal', form: 'auto' }),
        el('gang', 450, 14, 100, 40, '#BFE6FF', { schrift: 'normal', ausrichtung: 'mitte' }),
        z('tempo', 320, 62, 360, 210, '#FFFFFF', { schrift: 'normal' }),
        sym('akkutemp', 326, 292, 40, '#BFE6FF'),
        w('akkutemp', 372, 298, 300, 26, '#BFE6FF', { schrift: 'normal' }),
        seg('akkutemp', 326, 338, 348, 22, '#2E5070', '#7FD4FF', { akzent2: '#FFB86B', anzahl: 16, luecke: 30, min: -20, max: 60, leuchten: 1 }),
        z('akkutemp', 326, 372, 170, 60, '#FFFFFF', { schrift: 'normal', ausrichtung: 'links' }),
        el('modus', 500, 380, 174, 46, '#BFE6FF', { schrift: 'normal', ausrichtung: 'rechts' }),
        el('rund', 716, 24, 260, 260, '#EAF6FF', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#7FD4FF', schrift: 'normal', zahlen: true, stil: 'metall', leuchten: 1 }),
        w('reichweite', 706, 294, 280, 26, '#BFE6FF', { schrift: 'normal', ausrichtung: 'mitte' }),
        z('reichweite', 706, 322, 280, 78, '#FFFFFF', { schrift: 'normal' }),
        el('uhr', 776, 404, 200, 40, '#BFE6FF', { schrift: 'normal', ausrichtung: 'rechts' })
    ] },
    { name: 'ladestand', hintergrund: kombiForm(verlauf('#0F1B13', '#07100A')), elemente: [
        scheibe(300, 20, 410, '#0B160E'), luenette(300, 20, 410, '#2C5A3A', 4),
        kachel(14, 30, 280, 400, '#0C1810', 14, 2, '#2F6A44'), kachel(706, 30, 280, 400, '#0C1810', 14, 2, '#2F6A44'),
        el('rund', 300, 20, 410, 410, '#FFFFFF', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#E0E84B', akzent2: '#4BE38A', schrift: 'normal', zahlen: true, stil: 'metall', striche: 'fein', leuchten: 2 }),
        sym('stecker', 30, 44, 44, '#A8F0C4'),
        w('laden', 84, 52, 200, 28, '#A8F0C4', { schrift: 'normal' }),
        z('leistung', 30, 92, 250, 92, '#A8F0C4', { schrift: 'normal', ausrichtung: 'links' }),
        w('reichweite', 30, 200, 250, 26, '#D8EEDF', { schrift: 'normal' }),
        z('reichweite', 30, 228, 250, 90, '#FFFFFF', { schrift: 'normal', ausrichtung: 'links' }),
        sym('akkutemp', 30, 336, 40, '#D8EEDF'),
        z('akkutemp', 76, 328, 204, 52, '#D8EEDF', { schrift: 'normal', ausrichtung: 'links' }),
        z('kmstand', 30, 388, 250, 36, '#B5CDBD', { schrift: 'normal', ausrichtung: 'links' }),
        z('tempo', 716, 40, 260, 172, '#FFFFFF', { schrift: 'normal', ausrichtung: 'rechts' }),
        el('gang', 720, 222, 100, 60, '#FFFFFF', { schrift: 'normal', ausrichtung: 'links' }),
        el('uhr', 820, 222, 156, 60, '#E2F2E8', { schrift: 'normal', ausrichtung: 'rechts' }),
        w('aussen', 720, 302, 150, 26, '#B5CDBD', { schrift: 'normal' }),
        z('aussen', 716, 330, 260, 56, '#E2F2E8', { schrift: 'normal', ausrichtung: 'rechts' }),
        el('modus', 716, 390, 260, 36, '#B5CDBD', { schrift: 'normal', ausrichtung: 'rechts' })
    ] },
    { name: 'lotse', hintergrund: farbe('#0A0F14'), elemente: [
        kachel(310, 10, 380, 345, '#111A24', 18, 2, '#3A4A5A'), linie(0, 270, 300, 4, '#1E2A36', 2),
        el('modus', 20, 14, 200, 40, '#C8D2DC', { ausrichtung: 'links' }),
        z('tempo', 20, 60, 280, 200, '#FFFFFF', { schrift: 'sport' }),
        el('limit', 95, 280, 130, 130, '#FFFFFF', { schrift: 'schmal' }),
        el('navi', 320, 16, 360, 330, '#FFFFFF', { schrift: 'schmal', leuchten: 1 }),
        el('karte', 704, 24, 276, 250, '#FFFFFF', { blick: 'fahrt', rahmen: 3, akzent: '#FFC24A' }),
        sym('akku', 704, 290, 34, '#C8D2DC'),
        seg('akku', 746, 298, 234, 20, '#3A4656', '#FFC24A', { anzahl: 10, luecke: 30, min: 0, max: 100 }),
        z('akku', 704, 330, 130, 50, '#C8D2DC', { ausrichtung: 'links' }),
        z('reichweite', 840, 330, 140, 50, '#C8D2DC', { ausrichtung: 'rechts' }),
        el('gang', 400, 366, 200, 70, '#FFC24A', { ausrichtung: 'mitte' }),
        el('uhr', 704, 390, 276, 50, '#C8D2DC', { ausrichtung: 'rechts' })
    ] }
];

function arg(n) { var i = process.argv.indexOf(n); return i >= 0 ? process.argv[i + 1] : null; }

function lade(renderer) {
    var fenster = { navigator: { language: 'de' } };
    fenster.window = fenster;
    var kasten = vm.createContext({ window: fenster, navigator: fenster.navigator, document: { documentElement: { lang: 'de' } },
        JSON: JSON, Math: Math, Object: Object, Array: Array, String: String, Number: Number, isFinite: isFinite });
    vm.runInContext(fs.readFileSync(renderer, 'utf8'), kasten, { filename: 'tacho-designs.js' });
    // Galerie und Vorlagen der App anmelden, damit „basis“ = Name der Vorlage gilt
    ['tacho-galerie.js', 'tacho-vorlagen.js'].forEach(function (n) {
        vm.runInContext(fs.readFileSync(path.join(WEB, 'shared', n), 'utf8'), kasten, { filename: n });
    });
    // 0.1.43.30: Woerter im Bild kommen aus der Sprachdatei (wie in der App)
    if (fenster.PanoptesTacho.sprache) fenster.PanoptesTacho.sprache('de', JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'web', 'i18n', 'de.json'), 'utf8')).tacho_bild);
    return fenster.PanoptesTacho;
}

function roh(T, v) {
    return JSON.parse(JSON.stringify({ format: T.REGELN.FORMAT, version: 3, basis: v.name, hintergrund: v.hintergrund, elemente: v.elemente }));
}

function ueberlappt(a, b) { return a.x < b.x + b.b && b.x < a.x + a.b && a.y < b.y + b.h && b.y < a.y + a.h; }

function pruefe(T, v, sigs) {
    var f = [], E = T.REGELN, g = T.pruefeFrei(roh(T, v)), e = g.eigen, el = e.elemente, i, j;
    var info = function (t) { return E.FORMEN.indexOf(t) < 0 && t !== 'app' && t !== 'kamera'; };
    if (g.warnungen.length) f.push('R1 Warnungen: ' + g.warnungen.join(','));
    var n = T.pruefeFrei(JSON.parse(JSON.stringify(e)));
    if (JSON.stringify(n.eigen) !== JSON.stringify(e) || n.warnungen.length) f.push('R1 Prüfung ändert die Datei');
    if (e.version !== 3) f.push('R1 nicht version 3');
    if (e.basis !== v.name) f.push('R1 basis ' + e.basis);
    var tempo = [], werte = 0, texte = 0, symbole = 0, gang = false, sig = [];
    for (i = 0; i < el.length; i++) {
        var x = el[i];
        if (x.typ === 'app' || x.typ === 'kamera' || x.typ === 'medien') f.push('R4 ' + x.typ);
        if (x.typ === 'gang') gang = true;
        if (!info(x.typ)) continue;
        if (x.typ === 'text') texte++; else if (x.typ === 'symbol') symbole++; else { werte++; sig.push(x.typ + ':' + (x.wert || '')); }
        var k = T.kontrastElement(e, i);
        if (x.wert === 'tempo' && (x.typ === 'zahl' || x.typ === 'rund')) {
            tempo.push(i);
            if (!(k >= 7)) f.push('R3 Tempo-Kontrast ' + k.toFixed(2));
            if (x.typ === 'zahl' && (x.b < 250 || x.h < 170)) f.push('R2 Tempo-Zahl klein');
            if (x.typ === 'rund' && Math.min(x.b, x.h) < 300) f.push('R2 Tempo-Instrument klein');
        } else if (!(k >= 4.5)) f.push('R3 Kontrast ' + x.typ + '/' + (x.wert || x.wort || x.zeichen || '') + ' ' + k.toFixed(2));
        if (x.typ === 'karte') continue;
        for (j = i + 1; j < el.length; j++) {
            var y = el[j];
            if (!info(y.typ) || y.typ === 'karte') continue;
            if (ueberlappt(x, y)) f.push('R5 ' + x.typ + '/' + (x.wert || x.wort || x.zeichen || '') + ' überdeckt ' + y.typ + '/' + (y.wert || y.wort || y.zeichen || ''));
        }
    }
    if (tempo.length !== 1) f.push('R2 Tempo ' + tempo.length + '×');
    if (e.bild) f.push('R4 Bild');
    if (werte > 12) f.push('R4 Werte ' + werte);
    if (texte > 12) f.push('R4 Beschriftungen ' + texte);
    if (symbole > 8) f.push('R4 Symbole ' + symbole);
    if (!gang) f.push('R6 ohne Gang');
    var s = sig.sort().join('|');
    if (sigs[s]) f.push('R6 gleich wie ' + sigs[s]);
    sigs[s] = v.name;
    return { fehler: f, eigen: e };
}

function seite(renderer, datei) {
    var r = fs.readFileSync(renderer, 'utf8');
    var daten = {};
    var T = lade(renderer);
    VORLAGEN.forEach(function (v) { daten[v.name] = T.pruefeFrei(roh(T, v)).eigen; });
    var html = '<!DOCTYPE html><html lang="de"><head><meta charset="utf-8"><style>html,body{margin:0;height:100%;background:#000;overflow:hidden}'
        + 'canvas{display:block;width:100%;height:100%}</style></head><body><canvas id="c"></canvas><script>' + r + '</script><script>'
        + 'if(PanoptesTacho.sprache)PanoptesTacho.sprache("de",' + JSON.stringify(JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'web', 'i18n', 'de.json'), 'utf8')).tacho_bild) + ');'
        + 'var D=' + JSON.stringify(daten) + ';var q=(location.search.match(/d=([a-z]+)/)||[])[1];'
        + 'var t=PanoptesTacho.create(document.getElementById("c"),{design:"eigen"});var s=Date.now();'
        + 'function k(){var d=PanoptesTacho.demo((Date.now()-s)/1000+3);d.design="eigen";d.eigen=D[q];t.setze(d);}k();setInterval(k,200);'
        + '</script></body></html>';
    fs.writeFileSync(datei, html);
}

function main() {
    var renderer = arg('--renderer') || path.join(WEB, 'shared', 'tacho-designs.js');
    var T = lade(renderer);
    if (!T || !T.REGELN || T.REGELN.VERSION_V3 !== 3) { console.error('Renderer kann Format v3 nicht: ' + renderer); process.exit(2); }
    if (arg('--seite')) { seite(renderer, arg('--seite')); console.log('Seite: ' + arg('--seite')); return; }
    var nurPruef = process.argv.indexOf('--pruef') >= 0, fehler = [], sigs = {}, soll = {};
    VORLAGEN.forEach(function (v) {
        var r = pruefe(T, v, sigs);
        r.fehler.forEach(function (x) { fehler.push(v.name + ': ' + x); });
        soll[v.name + '.json'] = JSON.stringify(r.eigen, null, 2) + '\n';
    });
    if (nurPruef) {
        Object.keys(soll).forEach(function (d) {
            var p = path.join(ZIEL, d);
            var ist = fs.existsSync(p) ? fs.readFileSync(p, 'utf8').replace(/\r\n/g, '\n') : null;
            if (ist !== soll[d]) fehler.push(d + ': fehlt oder passt nicht (node tools/tacho_vorlagen_v3.js)');
        });
        // Galerie der App trägt dieselben Daten
        var tv = fs.readFileSync(GALERIE, 'utf8').match(/var V3 = (\{.*\});/);
        var drin = tv ? JSON.parse(tv[1]) : {};
        VORLAGEN.forEach(function (v) {
            if (JSON.stringify(drin[v.name]) !== JSON.stringify(JSON.parse(soll[v.name + '.json'])))
                fehler.push('tacho-vorlagen.js: v3-Daten von ' + v.name + ' veraltet (node tools/tacho_vorlagen_v3.js)');
        });
    } else if (!fehler.length) {
        if (!fs.existsSync(ZIEL)) fs.mkdirSync(ZIEL, { recursive: true });
        Object.keys(soll).forEach(function (d) { fs.writeFileSync(path.join(ZIEL, d), soll[d]); });
        // Galerie der App: v3-Fassungen in tacho-vorlagen.js eintragen (zwischen den Marken V3-ANFANG / V3-ENDE)
        var daten = {};
        VORLAGEN.forEach(function (v) { daten[v.name] = JSON.parse(soll[v.name + '.json']); });
        var t = fs.readFileSync(GALERIE, 'utf8');
        t = t.replace(/(\/\/ V3-ANFANG\r?\n)[\s\S]*?(\r?\n\s*\/\/ V3-ENDE)/, function (m, a, b) { return a + '    var V3 = ' + JSON.stringify(daten) + ';' + b; });
        fs.writeFileSync(GALERIE, t);
    }
    if (fehler.length) { console.error(fehler.join('\n')); process.exit(1); }
    console.log(JSON.stringify({ ok: true, vorlagen: VORLAGEN.map(function (v) { return v.name; }), geschrieben: !nurPruef }));
}

if (require.main === module) main();
module.exports = { VORLAGEN: VORLAGEN };
