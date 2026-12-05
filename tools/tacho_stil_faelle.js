#!/usr/bin/env node
/*
 * Vertragsfälle Stil-Paket (05.12.2026): erzeugt app/src/test/resources/tacho-stil-faelle.json aus dem Renderer
 * (pruefeFrei). Format wie tacho-v3-faelle.json: [{name, ein, aus, warnungen}]. TachoStilTest prüft den Kern dagegen;
 * das Designer-Kit legt dieselbe Datei als tacho-stil-faelle.json neben seine Fälle.
 *   node tools/tacho_stil_faelle.js [--pruef]
 */
'use strict';
var fs = require('fs'), path = require('path');
global.window = { navigator: { language: 'de' } };
global.document = { documentElement: { lang: 'de' } };
require(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'web', 'shared', 'tacho-designs.js'));
var T = window.PanoptesTacho;
// 0.1.43.30: Woerter im Bild kommen aus der Sprachdatei (wie in der App)
T.sprache('de', JSON.parse(require('fs').readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'web', 'i18n', 'de.json'), 'utf8')).tacho_bild);
var ZIEL = path.join(__dirname, '..', 'app', 'src', 'test', 'resources', 'tacho-stil-faelle.json');

var HG = { art: 'farbe', farbe: '#101418' };
var TEMPO = { typ: 'zahl', wert: 'tempo', x: 350, y: 150, b: 300, h: 180, farbe: '#FFFFFF' };
function d(version, hg, el) { return { format: 'panoptes-tacho-design', version: version, basis: 'klar', hintergrund: hg, elemente: el }; }
function mit(o, z) { var r = JSON.parse(JSON.stringify(o)); for (var k in z) r[k] = z[k]; return r; }
var RUND = { typ: 'rund', wert: 'tempo', x: 300, y: 20, b: 400, h: 400, farbe: '#FFFFFF' };

var FAELLE = [
    ['stil_alle_gueltig', d(3, mit(HG, { form: 'kombi' }), [mit(RUND, { stil: 'metall', striche: 'fein', leuchten: 2, schrift: 'sport' }),
        { typ: 'flaeche', x: 40, y: 60, b: 200, h: 120, farbe: '#202830', schraeg: -12 },
        { typ: 'reifen', x: 720, y: 80, b: 250, h: 300, farbe: '#FFFFFF', form: 'auto' }])],
    ['stil_v2_ohne_stil_bleibt_v2', d(2, HG, [TEMPO, { typ: 'gang', x: 40, y: 300, b: 100, h: 60, farbe: '#FFFFFF' }])],
    ['stil_standardwerte_werden_nicht_gespeichert', d(3, mit(HG, { form: 'rechteck' }), [mit(RUND, { stil: 'flach', striche: 'normal', leuchten: 0 }),
        { typ: 'flaeche', x: 40, y: 60, b: 200, h: 120, farbe: '#202830', schraeg: 0 },
        { typ: 'reifen', x: 720, y: 80, b: 250, h: 300, farbe: '#FFFFFF', form: 'zahlen' }])],
    ['stil_v2_mit_sport_wird_v3', d(2, HG, [mit(TEMPO, { schrift: 'sport' })])],
    ['stil_nur_leuchten_wird_v3', d(2, HG, [TEMPO, { typ: 'gang', x: 40, y: 300, b: 100, h: 60, farbe: '#FFFFFF', leuchten: 1 }])],
    ['stil_nur_kombi_wird_v3', d(2, mit(HG, { form: 'kombi' }), [TEMPO])],
    ['stil_grenzen', d(3, HG, [mit(RUND, { leuchten: 9 }), { typ: 'flaeche', x: 40, y: 60, b: 200, h: 120, farbe: '#202830', schraeg: 99 },
        { typ: 'flaeche', x: 40, y: 260, b: 200, h: 120, farbe: '#202830', schraeg: -99 }])],
    ['stil_leuchten_gerundet', d(3, HG, [mit(TEMPO, { leuchten: 1.6 })])],
    ['stil_unbekannte_werte_fallen_weg', d(3, mit(HG, { form: 'oval' }), [mit(RUND, { stil: 'gold', striche: 'dick', schrift: 'comic' }),
        { typ: 'reifen', x: 720, y: 80, b: 250, h: 300, farbe: '#FFFFFF', form: 'rund' }])],
    ['stil_leuchten_nur_erlaubte_typen', d(3, HG, [TEMPO, { typ: 'karte', x: 10, y: 220, b: 260, h: 200, farbe: '#FFFFFF', leuchten: 2 },
        { typ: 'flaeche', x: 700, y: 20, b: 200, h: 100, farbe: '#202830', leuchten: 2 },
        { typ: 'limit', x: 750, y: 300, b: 100, h: 100, farbe: '#FFFFFF', leuchten: 2 }])],
    ['stil_kombi_aussen_schwarz', d(3, { art: 'farbe', farbe: '#E0E4E8', form: 'kombi' },
        [mit(TEMPO, { farbe: '#000000' }), { typ: 'uhr', x: 0, y: 0, b: 30, h: 20, farbe: '#000000' }])],
    ['stil_schraeg_nur_flaeche', d(3, HG, [TEMPO, { typ: 'verlauf', x: 40, y: 60, b: 200, h: 120, farbe: '#202830', farbe2: '#000000', schraeg: 10 }])]
];

var aus = FAELLE.map(function (f) {
    var g = T.pruefeFrei(JSON.parse(JSON.stringify(f[1])));
    return { name: f[0], ein: f[1], aus: g.eigen, warnungen: g.warnungen };
});
var text = JSON.stringify(aus, null, 1) + '\n';
if (process.argv.indexOf('--pruef') >= 0) {
    var ist = fs.existsSync(ZIEL) ? fs.readFileSync(ZIEL, 'utf8').replace(/\r\n/g, '\n') : '';
    if (ist !== text) { console.error('tacho-stil-faelle.json veraltet (node tools/tacho_stil_faelle.js)'); process.exit(1); }
} else fs.writeFileSync(ZIEL, text);
console.log(JSON.stringify({ ok: true, faelle: aus.map(function (a) { return a.name + ':v' + a.aus.version + (a.warnungen.length ? ':' + a.warnungen.join(',') : ''); }) }));
