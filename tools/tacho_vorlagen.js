#!/usr/bin/env node
/*
 * Tacho-Vorlagen (0.1.43.30): erzeugt und prüft die Dateien unter docs/tacho-vorlagen/.
 *
 * Quelle ist app/src/main/assets/web/shared/tacho-vorlagen.js (dieselben Daten zeichnet die Galerie im Auto).
 * Geladen wird der echte Renderer tacho-designs.js (+ tacho-galerie.js), geprüft mit pruefeFrei wie beim Import.
 *
 *   node tools/tacho_vorlagen.js            schreibt <name>.json und index.json
 *   node tools/tacho_vorlagen.js --pruef    prüft nur (Exit 1 bei Abweichung oder Regelverstoß)
 *
 * Prüfregeln je Vorlage (dieselben prüft TachoVorlagenTest in Java gegen TachoFrei):
 *   R1 Format unverändert: pruefeFrei gibt keine Warnung und ändert nichts (Datei = Prüfergebnis).
 *   R2 Tempo genau einmal und groß: Zahl mindestens 250 × 170, Rundinstrument mindestens 300 × 300 Einheiten.
 *   R3 Tempo mit mindestens 7:1 Kontrast zur Fläche dahinter (Sonne und Nacht), alle anderen Werte mindestens 4,5:1.
 *   R4 Keine Ablenkung: kein Bild, kein App-Fenster, keine Medienzeile, höchstens 12 Elemente mit Information.
 *   R5 Werte überdecken sich nicht (nur auf der Karte darf etwas liegen, es bekommt dort eine eigene Unterlage).
 *   R6 Gang ist immer da; mindestens eine Galerie-Art; jede Vorlage ist anders zusammengesetzt.
 *   R7 Namen in allen Sprachen der App (vehicle_control.cluster_design_<name>) und eine Beschreibung (de, en).
 */
'use strict';
var fs = require('fs');
var path = require('path');
var vm = require('vm');

var BASIS = path.join(__dirname, '..');
var WEB = path.join(BASIS, 'app', 'src', 'main', 'assets', 'web');
var ZIEL = path.join(BASIS, 'docs', 'tacho-vorlagen');
var SPRACHEN = ['de', 'en', 'fr', 'it', 'nl', 'es', 'pt', 'tr', 'pl', 'hu'];

// Kurzbeschreibung für das Designer-Kit und die Galerie (die App zeigt nur den Namen und das Bild)
var BESCHREIBUNG = {
    klassik: { de: 'Drei Rundinstrumente mit Nadel, Tempo groß in der Mitte, warmes Licht.',
        en: 'Three needle dials, large speed in the middle, warm light.' },
    sprint: { de: 'Roter Segmentring, Leistung und Akku als hohe Säulen, Gang groß.',
        en: 'Red segment ring, power and battery as tall columns, large gear.' },
    mitternacht: { de: 'Fast nur das Tempo, gedämpftes Bernstein auf Schwarz, ruhig für die Nacht.',
        en: 'Almost only the speed, muted amber on black, calm at night.' },
    effizienz: { de: 'Verbrauch groß, Leistungsband mit Rekuperation, Reichweite im Blick.',
        en: 'Large consumption, power band with regeneration, range in view.' },
    kartenblick: { de: 'Straßenkarte fast über die ganze Fläche, Tempo und Abbiegepfeil links.',
        en: 'Road map across almost the whole area, speed and turn arrow on the left.' },
    reise: { de: 'Für die Langstrecke: Akkuring, Reichweite, Verbrauch der letzten 10 km, Limit, Pfeil.',
        en: 'For long trips: battery ring, range, consumption of the last 10 km, limit, arrow.' },
    lcd: { de: 'Helle Flüssigkristall-Fläche mit dunklen Ziffern, gut lesbar bei Sonne.',
        en: 'Light liquid-crystal look with dark digits, easy to read in sunlight.' },
    familie: { de: 'Große, freundliche Karten mit runden Ecken, wenige Werte, sehr gut lesbar.',
        en: 'Large friendly cards with round corners, few values, very easy to read.' },
    deutlich: { de: 'Gelb auf Schwarz, breite Schrift, Tempo riesig, Limit gut sichtbar.',
        en: 'Yellow on black, wide font, huge speed, clearly visible limit.' },
    winter: { de: 'Außentemperatur, Reifendruck, Akku und Reichweite im Blick, kühles Blau.',
        en: 'Outside temperature, tyre pressure, battery and range in view, cool blue.' },
    ladestand: { de: 'Akku als großer Ring, Ladeleistung und Reichweite daneben, Tempo bleibt groß.',
        en: 'Battery as a large ring, charging power and range beside it, speed stays large.' },
    lotse: { de: 'Großer Abbiegepfeil in der Mitte, kleine Karte rechts, Tempo und Limit links.',
        en: 'Large turn arrow in the middle, small map on the right, speed and limit on the left.' }
};

/** Renderer im Sandkasten laden (ohne Browser, ohne Netz). */
function lade() {
    var fenster = { navigator: { language: 'de' } };
    fenster.window = fenster;
    var kasten = vm.createContext({ window: fenster, navigator: fenster.navigator, document: { documentElement: { lang: 'de' } },
        JSON: JSON, Math: Math, Object: Object, Array: Array, String: String, Number: Number, isFinite: isFinite });
    ['tacho-designs.js', 'tacho-galerie.js', 'tacho-vorlagen.js'].forEach(function (n) {
        vm.runInContext(fs.readFileSync(path.join(WEB, 'shared', n), 'utf8'), kasten, { filename: n });
    });
    // 0.1.43.30: Woerter im Bild kommen aus der Sprachdatei (wie in der App)
    if (fenster.PanoptesTacho.sprache) fenster.PanoptesTacho.sprache('de', JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'web', 'i18n', 'de.json'), 'utf8')).tacho_bild);
    return fenster.PanoptesTacho;
}

function i18n() {
    var r = {};
    SPRACHEN.forEach(function (l) { r[l] = JSON.parse(fs.readFileSync(path.join(WEB, 'i18n', l + '.json'), 'utf8')); });
    return r;
}

function infoTyp(T, t) { return T.REGELN.FORMEN.indexOf(t) < 0 && t !== 'app'; }
function ueberlappt(a, b) { return a.x < b.x + b.b && b.x < a.x + a.b && a.y < b.y + b.h && b.y < a.y + a.h; }
function aufKarte(el, i) {
    var e = el[i], cx = e.x + e.b / 2, cy = e.y + e.h / 2;
    for (var j = 0; j < el.length; j++) {
        var k = el[j];
        if (k.typ === 'karte' && j < i && cx >= k.x && cx <= k.x + k.b && cy >= k.y && cy <= k.y + k.h) return true;
    }
    return false;
}

/** Prüfregeln R1–R7. Ergebnis: Liste der Verstöße (leer = gut). */
function pruefe(T, name, sprachen, alle) {
    var f = [], g = T.vorlageDatei(name, 2);
    if (!g) return ['nicht angemeldet'];
    var e = g.eigen, el = e.elemente, i, j;
    // R1
    if (g.warnungen.length) f.push('R1 Warnungen: ' + g.warnungen.join(','));
    var nochmal = T.pruefeFrei(JSON.parse(JSON.stringify(e)));
    if (JSON.stringify(nochmal.eigen) !== JSON.stringify(e) || nochmal.warnungen.length) f.push('R1 Prüfung ändert die Datei');
    if (e.format !== 'panoptes-tacho-design' || e.version !== 2 || e.basis !== name) f.push('R1 Kopf');
    if (JSON.stringify(e).length > T.REGELN.MAX_ZEICHEN) f.push('R1 zu groß');
    // „Als Vorlage nehmen“ übernimmt die Vorlage vollständig in den Editor
    var zv = T.zuElementen(T.vorlage(name), name);
    if (!zv.zerlegt || JSON.stringify(zv.eigen) !== JSON.stringify(T.vorlageDatei(name).eigen)) f.push('R1 Editor übernimmt die Vorlage nicht vollständig');
    // R2
    var tempo = [];
    for (i = 0; i < el.length; i++) if (el[i].wert === 'tempo') tempo.push(i);
    if (tempo.length !== 1) f.push('R2 Tempo ' + tempo.length + '×');
    else {
        var t = el[tempo[0]];
        if (t.typ === 'zahl' && (t.b < 250 || t.h < 170)) f.push('R2 Tempo-Zahl zu klein ' + t.b + '×' + t.h);
        if (t.typ === 'rund' && Math.min(t.b, t.h) < 300) f.push('R2 Tempo-Instrument zu klein ' + t.b + '×' + t.h);
        var kt = T.kontrastElement(e, tempo[0]);
        if (!(kt >= 7)) f.push('R3 Tempo-Kontrast ' + kt.toFixed(2));
    }
    // R3, R4
    var info = 0;
    for (i = 0; i < el.length; i++) {
        if (!infoTyp(T, el[i].typ)) continue;
        info++;
        var k = T.kontrastElement(e, i);
        if (!(k >= 4.5)) f.push('R3 Kontrast ' + el[i].typ + '/' + (el[i].wert || '') + ' ' + k.toFixed(2));
        if (el[i].typ === 'medien') f.push('R4 Medienzeile');
    }
    if (e.bild) f.push('R4 Bild');
    for (i = 0; i < el.length; i++) if (el[i].typ === 'app') f.push('R4 App-Fenster');
    if (info > 12) f.push('R4 zu viele Werte: ' + info);
    // R5
    for (i = 0; i < el.length; i++) {
        if (!infoTyp(T, el[i].typ) || el[i].typ === 'karte') continue;
        for (j = i + 1; j < el.length; j++) {
            if (!infoTyp(T, el[j].typ) || el[j].typ === 'karte') continue;
            if (ueberlappt(el[i], el[j])) f.push('R5 ' + el[i].typ + '/' + (el[i].wert || '') + ' überdeckt ' + el[j].typ + '/' + (el[j].wert || ''));
        }
        for (j = 0; j < el.length; j++)
            if (el[j].typ === 'karte' && ueberlappt(el[i], el[j]) && !aufKarte(el, i)) f.push('R5 ' + el[i].typ + ' ragt in die Karte');
    }
    // R6
    if (!el.some(function (x) { return x.typ === 'gang'; })) f.push('R6 ohne Gang');
    var arten = T.vorlageArten(name);
    if (!arten.length || arten.some(function (a) { return T.ARTEN.indexOf(a) < 0; })) f.push('R6 Arten');
    var sig = function (n) {
        return T.vorlageDatei(n, 2).eigen.elemente.filter(function (x) { return infoTyp(T, x.typ); })
            .map(function (x) { return x.typ + ':' + (x.wert || x.form || ''); }).sort().join('|');
    };
    alle.forEach(function (n) { if (n !== name && sig(n) === sig(name) && name > n) f.push('R6 gleich zusammengesetzt wie ' + n); });
    // R7
    SPRACHEN.forEach(function (l) {
        var vc = sprachen[l].vehicle_control || {};
        if (!(String(vc['cluster_design_' + name] || '').length > 1)) f.push('R7 Name fehlt: ' + l);
    });
    if (!BESCHREIBUNG[name] || !BESCHREIBUNG[name].de || !BESCHREIBUNG[name].en) f.push('R7 Beschreibung fehlt');
    return f;
}

function index(T, sprachen) {
    return {
        format: 'panoptes-tacho-vorlagen', version: 1,
        hinweis: 'Vorlagen im Format panoptes-tacho-design Version 2 (siehe docs/TACHO_GESTALTEN.md). Erzeugt mit tools/tacho_vorlagen.js.',
        vorlagen: T.VORLAGEN.map(function (n) {
            var namen = {};
            SPRACHEN.forEach(function (l) { namen[l] = sprachen[l].vehicle_control['cluster_design_' + n]; });
            return { name: n, datei: n + '.json', bild: 'bilder/' + n + '.png', arten: T.vorlageArten(n), namen: namen,
                beschreibung: BESCHREIBUNG[n] };
        })
    };
}

function text(o) { return JSON.stringify(o, null, 2) + '\n'; }

function main() {
    var nurPruef = process.argv.indexOf('--pruef') >= 0;
    var T = lade(), sprachen = i18n(), fehler = [];
    if (!T || !T.VORLAGEN || T.VORLAGEN.length < 12) { console.error('weniger als 12 Vorlagen angemeldet'); process.exit(1); }
    T.VORLAGEN.forEach(function (n) {
        pruefe(T, n, sprachen, T.VORLAGEN).forEach(function (x) { fehler.push(n + ': ' + x); });
    });
    var soll = {};
    T.VORLAGEN.forEach(function (n) { soll[n + '.json'] = text(T.vorlageDatei(n, 2).eigen); });
    soll['index.json'] = text(index(T, sprachen));
    if (nurPruef) {
        Object.keys(soll).forEach(function (d) {
            var p = path.join(ZIEL, d);
            var ist = fs.existsSync(p) ? fs.readFileSync(p, 'utf8').replace(/\r\n/g, '\n') : null;
            if (ist !== soll[d]) fehler.push(d + ': Datei fehlt oder passt nicht zu tacho-vorlagen.js (node tools/tacho_vorlagen.js)');
        });
        (fs.existsSync(ZIEL) ? fs.readdirSync(ZIEL) : []).forEach(function (d) {
            if (/\.json$/.test(d) && !soll[d]) fehler.push(d + ': gehört zu keiner Vorlage');
        });
    } else if (!fehler.length) {
        if (!fs.existsSync(ZIEL)) fs.mkdirSync(ZIEL, { recursive: true });
        Object.keys(soll).forEach(function (d) { fs.writeFileSync(path.join(ZIEL, d), soll[d]); });
    }
    if (fehler.length) { console.error(fehler.join('\n')); process.exit(1); }
    console.log(JSON.stringify({ ok: true, vorlagen: T.VORLAGEN, geschrieben: !nurPruef }));
}

if (require.main === module) main();
module.exports = { lade: lade, pruefe: pruefe, BESCHREIBUNG: BESCHREIBUNG };
