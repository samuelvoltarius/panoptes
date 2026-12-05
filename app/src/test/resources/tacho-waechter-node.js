// 0.1.43.30 (TachoKameraDiebstahlTest): fuehrt den echten Tacho-Renderer (tacho-designs.js) in Node aus und meldet,
// welche Texte gezeichnet werden. Aufruf: node tacho-waechter-node.js <pfad zu tacho-designs.js>
var fs = require('fs');
var src = fs.readFileSync(process.argv[2], 'utf8');
var texte = [], bilder = 0;
function ctx() {
    var t = {
        fillText: function (s) { texte.push(String(s)); },
        drawImage: function () { bilder++; },
        measureText: function (s) { return { width: String(s).length * 10 }; },
        createRadialGradient: function () { return { addColorStop: function () {} }; },
        createLinearGradient: function () { return { addColorStop: function () {} }; },
        createPattern: function () { return {}; },
        getImageData: function () { return { data: [0, 0, 0, 0] }; },
        setLineDash: function () {}
    };
    return new Proxy(t, { get: function (o, k) { return k in o ? o[k] : function () { return { addColorStop: function () {} }; }; } });
}
var c = ctx();
var canvas = { clientWidth: 1000, clientHeight: 450, width: 1000, height: 450, getContext: function () { return c; } };
function Image() { this.complete = true; this.naturalWidth = 160; this.naturalHeight = 90; }
var win = { requestAnimationFrame: function () {}, addEventListener: function () {}, devicePixelRatio: 1 };
var doc = { documentElement: { lang: 'de' }, createElement: function () { return canvas; } };
new Function('window', 'document', 'navigator', 'Image', src)(win, doc, { language: 'de' }, Image);
var T = win.PanoptesTacho;
// 0.1.43.30: Woerter kommen aus der Sprachdatei (wie in der App)
T.sprache('de', JSON.parse(fs.readFileSync(require('path').join(require('path').dirname(process.argv[2]), '..', 'i18n', 'de.json'), 'utf8')).tacho_bild);
function lauf(t, d) { texte = []; bilder = 0; t.setze(d); t.jetztZeichnen(); return { texte: texte.slice(), bilder: bilder }; }
var erg = {};
erg.typ = T.REGELN.TYPEN.indexOf('waechter') >= 0;
var e = T.leerFrei();
e.elemente.push({ typ: 'waechter', x: 20, y: 20, b: 420, h: 140, farbe: '#FFFFFF' });
var g = T.pruefeFrei(e).eigen;
erg.bleibt = !!g && g.elemente.some(function (x) { return x.typ === 'waechter'; });
var BILD = 'data:image/jpeg;base64,/9j/AAAA';
var t = T.create(canvas, {});
t.eigen(g);
erg.element = lauf(t, { gang: 'P', waechter: { n: 2, abschreckung: 1, stand: 's1', p: true, hinweis: true, bild: BILD } });
erg.elementOhneP = lauf(t, { gang: 'D', waechter: { n: 2, abschreckung: 0, stand: 's1', p: false, hinweis: true } });
erg.elementLeer = lauf(t, { gang: 'D' });
var t2 = T.create(canvas, {});
t2.design(T.DESIGNS[0]);
erg.zeile = lauf(t2, { gang: 'P', waechter: { n: 1, abschreckung: 0, stand: 's2', p: true, hinweis: true } });
erg.zeileFahrt = lauf(t2, { gang: 'D', waechter: { n: 1, abschreckung: 0, stand: 's2', p: false, hinweis: true } });
erg.zeileAus = lauf(t2, { gang: 'P', waechter: { n: 3, abschreckung: 0, stand: 's3', p: true, hinweis: false } });
erg.zeileWarn = lauf(t2, { gang: 'P', warn: { hinweis: 'akku' }, waechter: { n: 3, abschreckung: 0, stand: 's3', p: true, hinweis: true } });
// nur ASCII ausgeben (Windows-Konsolen-Kodierung egal)
var BS = String.fromCharCode(92);
console.log(JSON.stringify(erg).replace(/[^ -~]/g, function (z) { return BS + 'u' + ('000' + z.charCodeAt(0).toString(16)).slice(-4); }));
