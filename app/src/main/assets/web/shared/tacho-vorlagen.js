/**
 * Panoptes — Tacho-Vorlagen (0.1.43.30). 12 weitere eigene Designs für die Tacho-Galerie, jedes als echtes Design der
 * Version 2 (Format panoptes-tacho-design, nur Elemente des freien Editors). Damit ist das Galerie-Design genau die
 * Vorlage: „Als Vorlage nehmen“ übernimmt es vollständig in den Editor, und dieselben Daten liegen als Dateien unter
 * docs/tacho-vorlagen/ (für das Designer-Kit auf der Webseite und die Galerie zum Teilen; erzeugt und geprüft mit
 * tools/tacho_vorlagen.js).
 *
 * Eigene Gestaltung, nichts aus anderen Apps. Regeln (Prüfung in tools/tacho_vorlagen.js und TachoVorlagenTest):
 * Format unverändert (Prüfung pruefeFrei / TachoFrei ohne jede Warnung), Tempo groß und mit mindestens 7:1 Kontrast,
 * alle anderen Werte mindestens 4,5:1, kein Bild, kein App-Fenster, keine Medienzeile (keine Ablenkung), höchstens
 * 12 Elemente mit Information. Nichts blinkt (das Format kennt keine Zeitfelder).
 * Laden NACH tacho-designs.js und tacho-galerie.js. ES5 (WebView 74 am Auto).
 */
(function () {
    'use strict';
    var T = window.PanoptesTacho;
    if (!T || !T.registriere || !T.pruefeFrei) return;

    function z(wert, x, y, b, h, farbe, o) {
        var e = { typ: 'zahl', wert: wert, x: x, y: y, b: b, h: h, farbe: farbe, schrift: 'schmal', ausrichtung: 'mitte' };
        return mit(e, o);
    }
    function mit(e, o) {
        if (o) for (var k in o) if (o.hasOwnProperty(k)) e[k] = o[k];
        return e;
    }
    function el(typ, x, y, b, h, farbe, o) { return mit({ typ: typ, x: x, y: y, b: b, h: h, farbe: farbe }, o); }
    function verlauf(a, b) { return { art: 'verlauf', farbe: a, farbe2: b, richtung: 'senkrecht' }; }
    function farbe(a) { return { art: 'farbe', farbe: a, farbe2: a, richtung: 'senkrecht' }; }
    // Gestaltung ohne Information (liegt hinter allen Werten): Zifferblatt-Scheibe, Lünette, Kachel, Kachel mit Rand
    function scheibe(x, y, d, f) { return el('flaeche', x, y, d, d, f, { ecken: 100 }); }
    function luenette(x, y, d, f, dicke) { return el('ring', x, y, d, d, f, { dicke: dicke }); }
    function kachel(x, y, b, h, f, ecken) { return el('flaeche', x, y, b, h, f, { ecken: ecken }); }
    function rahmen(x, y, b, h, rand, rf, f, ecken) {
        return [kachel(x, y, b, h, rf, ecken), kachel(x + rand, y + rand, b - 2 * rand, h - 2 * rand, f, ecken)];
    }
    function streifen(x, y, b, h, f1, f2, richtung) { return el('verlauf', x, y, b, h, f1, { farbe2: f2, richtung: richtung || 'waagrecht' }); }
    function flach(l) { var r = []; for (var i = 0; i < l.length; i++) r = r.concat(l[i]); return r; }

    // Reihenfolge = TachoAnsicht.VORLAGEN (Vertragstest)
    var VORLAGEN = [
        // 1 Klassisch: drei Rundinstrumente mit Nadel, Tempo groß in der Mitte, warmes Licht
        { name: 'klassik', arten: ['analog'], hintergrund: verlauf('#1C1A17', '#0B0B0A'), deko: flach([streifen(0, 0, 1000, 70, '#26231F', '#1C1A17', 'senkrecht'),
            scheibe(20, 85, 285, '#151412'), luenette(20, 85, 285, '#5E574E', 5),
            scheibe(315, 20, 370, '#151412'), luenette(315, 20, 370, '#6E665B', 6), luenette(345, 50, 310, '#2C2925', 2),
            scheibe(690, 95, 270, '#151412'), luenette(690, 95, 270, '#5E574E', 5),
            el('linie', 30, 384, 940, 6, '#2E2A25', { dicke: 2 })]), elemente: [
            el('rund', 20, 85, 285, 285, '#EDE6D6', { wert: 'leistung', form: 'nadel', min: -40, max: 120, drehung: 0, akzent: '#E8792B', schrift: 'normal' }),
            el('rund', 315, 20, 370, 370, '#F7F1E5', { wert: 'tempo', form: 'nadel', min: 0, max: 180, drehung: 0, akzent: '#E8792B', schrift: 'normal' }),
            el('rund', 690, 95, 270, 270, '#EDE6D6', { wert: 'akku', form: 'nadel', min: 0, max: 100, drehung: 0, akzent: '#7FC8A9', schrift: 'normal' }),
            el('uhr', 30, 14, 170, 48, '#D2CABB', { schrift: 'normal', ausrichtung: 'links' }),
            z('aussen', 800, 14, 170, 48, '#D2CABB', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('gang', 440, 396, 120, 50, '#F0A060', { schrift: 'normal', ausrichtung: 'mitte' }),
            z('reichweite', 30, 396, 230, 46, '#D2CABB', { schrift: 'normal', ausrichtung: 'links' }),
            z('kmstand', 740, 396, 230, 46, '#B9B1A3', { schrift: 'normal', ausrichtung: 'rechts' })
        ] },
        // 2 Sprint: Segmentring rot, Leistung und Akku als hohe Säulen, Gang groß
        { name: 'sprint', arten: ['digital'], hintergrund: farbe('#0A0A0C'), deko: flach([rahmen(24, 20, 266, 420, 3, '#3A0A08', '#111115', 6), rahmen(714, 20, 262, 420, 3, '#3A0A08', '#111115', 6),
            scheibe(300, 40, 400, '#111115'), luenette(290, 30, 420, '#2C2C34', 4), luenette(360, 100, 280, '#1E1E24', 2),
            el('linie', 100, 270, 170, 6, '#E10600', { dicke: 3 })]), elemente: [
            el('flaeche', 0, 0, 1000, 8, '#E10600', { ecken: 0 }),
            el('rund', 290, 30, 420, 420, '#FFFFFF', { wert: 'tempo', form: 'balken', min: 0, max: 200, drehung: 0, akzent: '#FF3B2A', schrift: 'schmal' }),
            el('balken', 40, 40, 44, 370, '#5A5A64', { wert: 'leistung', richtung: 'senkrecht', min: -50, max: 150, akzent: '#FF4B3A' }),
            z('leistung', 100, 150, 180, 110, '#FFFFFF', { ausrichtung: 'links' }),
            el('gang', 740, 40, 160, 160, '#FFD400', { ausrichtung: 'mitte' }),
            el('balken', 916, 40, 44, 370, '#5A5A64', { wert: 'akku', richtung: 'senkrecht', min: 0, max: 100, akzent: '#34E07A' }),
            z('akku', 730, 230, 170, 80, '#FFFFFF', { ausrichtung: 'rechts' }),
            el('limit', 790, 325, 110, 110, '#FFFFFF', { schrift: 'schmal' }),
            el('uhr', 100, 380, 180, 56, '#C8C8D0', { ausrichtung: 'links' })
        ] },
        // 3 Mitternacht: fast nur das Tempo, gedämpftes Bernstein auf Schwarz, ruhig für die Nacht
        { name: 'mitternacht', arten: ['ruhig', 'digital'], hintergrund: farbe('#000000'), deko: flach([luenette(445, 25, 110, '#24190E', 2)]), elemente: [
            z('tempo', 290, 90, 420, 240, '#D9963F'),
            el('gang', 450, 30, 100, 56, '#B57E3A', { ausrichtung: 'mitte' }),
            el('linie', 380, 342, 240, 8, '#3A2A18', { dicke: 2 }),
            z('akku', 330, 360, 160, 56, '#B57E3A', { ausrichtung: 'rechts' }),
            z('reichweite', 510, 360, 180, 56, '#B57E3A', { ausrichtung: 'links' })
        ] },
        // 4 Effizienz: Verbrauch groß, Leistungsband mit Rekuperation links von der Null, Reichweite
        { name: 'effizienz', arten: ['ruhig', 'digital'], hintergrund: verlauf('#0C1C15', '#06100C'), deko: flach([rahmen(20, 20, 350, 260, 2, '#1F4A36', '#0F2219', 14), rahmen(690, 20, 290, 260, 2, '#1F4A36', '#0F2219', 14),
            rahmen(20, 282, 960, 152, 2, '#1F4A36', '#0D1E16', 14)]), elemente: [
            el('verbrauch', 30, 30, 330, 230, '#E2F6EA', { schrift: 'normal', ausrichtung: 'mitte', art: 'beide' }),
            z('tempo', 380, 40, 300, 210, '#FFFFFF', { schrift: 'normal' }),
            z('reichweite', 700, 50, 270, 120, '#9BE8BA', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('gang', 700, 180, 270, 70, '#E2F6EA', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('balken', 50, 290, 900, 34, '#4E7A64', { wert: 'leistung', richtung: 'waagrecht', min: -60, max: 120, akzent: '#5EE3A1' }),
            z('leistung', 400, 340, 200, 80, '#E2F6EA', { schrift: 'normal' }),
            z('akku', 50, 350, 200, 66, '#E2F6EA', { schrift: 'normal', ausrichtung: 'links' }),
            el('uhr', 750, 350, 200, 66, '#B5D9C4', { schrift: 'normal', ausrichtung: 'rechts' })
        ] },
        // 5 Kartenblick: Straßenkarte fast über die ganze Fläche, Tempo und Pfeil in einer Spalte links
        { name: 'kartenblick', arten: ['navi'], hintergrund: farbe('#0C1118'), deko: flach([kachel(0, 0, 266, 450, '#111822', 0), el('linie', 266, 20, 4, 410, '#24364A', { dicke: 2 }),
            rahmen(6, 62, 258, 176, 2, '#2A4058', '#16202C', 12)]), elemente: [
            el('karte', 272, 14, 714, 422, '#FFFFFF', { blick: 'fahrt', rahmen: 3, akzent: '#35D0E6' }),
            el('uhr', 10, 10, 140, 48, '#C9D3DE', { ausrichtung: 'links' }),
            el('gang', 160, 10, 100, 48, '#FFFFFF', { ausrichtung: 'rechts' }),
            z('tempo', 10, 62, 250, 172, '#FFFFFF'),
            z('akku', 10, 238, 250, 44, '#C9D3DE'),
            el('navi', 10, 286, 250, 160, '#FFFFFF', { schrift: 'schmal' }),
            el('limit', 886, 28, 86, 86, '#FFFFFF', { schrift: 'schmal' })
        ] },
        // 6 Reise: alles für die Langstrecke, Akkuring, Reichweite, gleitender Verbrauch, Limit, Pfeil
        { name: 'reise', arten: ['navi', 'digital'], hintergrund: verlauf('#111A28', '#070B12'), deko: flach([streifen(0, 0, 1000, 72, '#1A2638', '#111A28', 'senkrecht'), el('linie', 0, 70, 1000, 4, '#2A3C55', { dicke: 2 }),
            scheibe(24, 80, 260, '#0C1320'), luenette(24, 80, 260, '#2F4766', 3),
            rahmen(700, 80, 290, 190, 2, '#2F4766', '#0E1626', 14), el('linie', 24, 340, 952, 4, '#22324A', { dicke: 2 })]), elemente: [
            el('uhr', 24, 14, 200, 50, '#C3D0E0', { schrift: 'normal', ausrichtung: 'links' }),
            el('gang', 450, 14, 100, 50, '#FFFFFF', { schrift: 'normal', ausrichtung: 'mitte' }),
            z('aussen', 776, 14, 200, 50, '#C3D0E0', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('rund', 24, 80, 260, 260, '#EAF0F8', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#6FD3FF', schrift: 'normal' }),
            z('tempo', 310, 78, 380, 210, '#FFFFFF', { schrift: 'normal' }),
            z('reichweite', 310, 292, 380, 72, '#9FD8FF', { schrift: 'normal' }),
            el('limit', 710, 92, 110, 110, '#FFFFFF', { schrift: 'normal' }),
            el('navi', 830, 80, 150, 180, '#FFFFFF', { schrift: 'normal' }),
            el('verbrauch', 24, 346, 280, 100, '#C3D0E0', { schrift: 'normal', ausrichtung: 'mitte', art: 'gleitend' }),
            z('kmstand', 700, 388, 276, 48, '#A9B6C6', { schrift: 'normal', ausrichtung: 'rechts' })
        ] },
        // 7 Retro-LCD: helle Flüssigkristall-Fläche mit dunklen Ziffern, gut bei Sonne
        { name: 'lcd', arten: ['digital', 'ruhig'], hintergrund: verlauf('#C2D2AE', '#ADC096'), deko: flach([kachel(6, 6, 988, 438, '#8EA27A', 10)]), elemente: [
            el('flaeche', 12, 12, 976, 426, '#B8C9A2', { ecken: 6 }),
            el('linie', 40, 300, 920, 6, '#7D8E6A', { dicke: 3 }),
            el('uhr', 40, 24, 200, 56, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
            el('gang', 780, 24, 180, 64, '#16210F', { schrift: 'breit', ausrichtung: 'rechts' }),
            z('tempo', 240, 70, 520, 230, '#0E160A', { schrift: 'breit' }),
            el('balken', 40, 322, 520, 40, '#6E805C', { wert: 'akku', richtung: 'waagrecht', min: 0, max: 100, akzent: '#1E2A16' }),
            z('akku', 580, 316, 170, 56, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
            z('reichweite', 760, 316, 200, 56, '#16210F', { schrift: 'breit', ausrichtung: 'rechts' }),
            z('leistung', 40, 380, 240, 50, '#16210F', { schrift: 'breit', ausrichtung: 'links' }),
            z('kmstand', 660, 384, 300, 46, '#2A3820', { schrift: 'breit', ausrichtung: 'rechts' })
        ] },
        // 8 Familie: große, freundliche Karten mit runden Ecken, wenige Werte, sehr gut lesbar
        { name: 'familie', arten: ['ruhig', 'digital'], hintergrund: farbe('#13202E'), deko: flach([el('linie', 60, 34, 120, 8, '#5AA9E6', { dicke: 6 }), el('linie', 680, 34, 80, 8, '#5FD39A', { dicke: 6 }),
            el('linie', 680, 244, 80, 8, '#F2A65A', { dicke: 6 })]), elemente: [
            el('flaeche', 20, 20, 600, 410, '#1F344A', { ecken: 22 }),
            z('tempo', 50, 50, 540, 270, '#FFFFFF', { schrift: 'normal' }),
            el('uhr', 50, 340, 250, 70, '#E1EAF2', { schrift: 'normal', ausrichtung: 'links' }),
            el('gang', 400, 340, 190, 70, '#FFD27A', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('flaeche', 640, 20, 340, 200, '#1F4A3C', { ecken: 30 }),
            z('akku', 660, 50, 300, 140, '#FFFFFF', { schrift: 'normal' }),
            el('flaeche', 640, 230, 340, 200, '#4A3524', { ecken: 30 }),
            z('reichweite', 660, 260, 300, 140, '#FFFFFF', { schrift: 'normal' })
        ] },
        // 9 Deutlich: Gelb auf Schwarz, breite Schrift, Tempo riesig, Limit gut sichtbar (barrierearm)
        { name: 'deutlich', arten: ['ruhig', 'digital'], hintergrund: farbe('#000000'), deko: [], elemente: [
            z('tempo', 20, 30, 640, 330, '#FFE500', { schrift: 'breit' }),
            el('linie', 680, 30, 8, 390, '#FFFFFF', { dicke: 6 }),
            el('limit', 740, 24, 200, 190, '#FFFFFF', { schrift: 'breit' }),
            z('akku', 704, 230, 276, 100, '#FFFFFF', { schrift: 'breit' }),
            z('reichweite', 704, 344, 276, 86, '#FFFFFF', { schrift: 'breit' }),
            el('gang', 20, 366, 220, 76, '#FFFFFF', { schrift: 'breit', ausrichtung: 'links' })
        ] },
        // 10 Winter: Außentemperatur, Reifendruck, Akku und Reichweite im Blick, kühles Blau
        { name: 'winter', arten: ['ruhig', 'digital'], hintergrund: verlauf('#0F2436', '#071420'), deko: flach([rahmen(14, 140, 290, 300, 2, '#2E5878', '#0D2032', 16), rahmen(310, 280, 380, 160, 2, '#2E5878', '#0D2032', 16),
            scheibe(716, 24, 260, '#0A1B2A'), luenette(716, 24, 260, '#3B6E94', 3)]), elemente: [
            z('aussen', 24, 16, 260, 110, '#BFE6FF', { schrift: 'normal', ausrichtung: 'links' }),
            el('reifen', 24, 150, 270, 284, '#E6F4FF', { schrift: 'normal' }),
            z('tempo', 320, 62, 360, 210, '#FFFFFF', { schrift: 'normal' }),
            el('gang', 450, 14, 100, 40, '#BFE6FF', { schrift: 'normal', ausrichtung: 'mitte' }),
            el('verbrauch', 320, 290, 360, 146, '#CFE9FF', { schrift: 'normal', ausrichtung: 'mitte', art: 'gleitend' }),
            el('rund', 716, 24, 260, 260, '#EAF6FF', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#7FD4FF', schrift: 'normal' }),
            z('reichweite', 706, 300, 280, 100, '#FFFFFF', { schrift: 'normal' }),
            el('uhr', 776, 400, 200, 44, '#BFE6FF', { schrift: 'normal', ausrichtung: 'rechts' })
        ] },
        // 11 Ladestand: Akku als großer Ring in der Mitte, Ladeleistung und Reichweite links, Tempo bleibt groß rechts
        { name: 'ladestand', arten: ['ruhig'], hintergrund: verlauf('#0F1B13', '#07100A'), deko: flach([scheibe(300, 20, 410, '#0B160E'), luenette(300, 20, 410, '#2C5A3A', 4), luenette(340, 60, 330, '#17301F', 2),
            rahmen(14, 30, 280, 400, 2, '#25452F', '#0C1810', 14), rahmen(706, 30, 280, 400, 2, '#25452F', '#0C1810', 14)]), elemente: [
            el('rund', 300, 20, 400, 410, '#FFFFFF', { wert: 'akku', form: 'ring', min: 0, max: 100, drehung: 0, akzent: '#4BE38A', schrift: 'normal' }),
            z('reichweite', 24, 40, 260, 120, '#FFFFFF', { schrift: 'normal', ausrichtung: 'links' }),
            z('leistung', 24, 180, 260, 100, '#A8F0C4', { schrift: 'normal', ausrichtung: 'links' }),
            el('gang', 24, 300, 120, 60, '#FFFFFF', { schrift: 'normal', ausrichtung: 'links' }),
            z('kmstand', 24, 380, 260, 50, '#B5CDBD', { schrift: 'normal', ausrichtung: 'links' }),
            z('tempo', 716, 40, 260, 180, '#FFFFFF', { schrift: 'normal', ausrichtung: 'rechts' }),
            el('uhr', 716, 250, 260, 80, '#E2F2E8', { schrift: 'normal', ausrichtung: 'rechts' }),
            z('aussen', 716, 350, 260, 70, '#B5CDBD', { schrift: 'normal', ausrichtung: 'rechts' })
        ] },
        // 12 Lotse: großer Abbiegepfeil in der Mitte, Karte klein rechts, Tempo und Limit links
        { name: 'lotse', arten: ['navi'], hintergrund: farbe('#0A0F14'), deko: flach([rahmen(310, 10, 380, 345, 2, '#3A4A5A', '#111A24', 18), el('linie', 0, 270, 300, 4, '#1E2A36', { dicke: 2 })]), elemente: [
            el('navi', 320, 16, 360, 330, '#FFFFFF', { schrift: 'schmal' }),
            z('tempo', 20, 60, 280, 200, '#FFFFFF'),
            el('limit', 95, 280, 130, 130, '#FFFFFF', { schrift: 'schmal' }),
            el('karte', 704, 24, 276, 250, '#FFFFFF', { blick: 'fahrt', rahmen: 3, akzent: '#FFC24A' }),
            z('akku', 704, 296, 130, 60, '#C8D2DC', { ausrichtung: 'links' }),
            z('reichweite', 840, 296, 140, 60, '#C8D2DC', { ausrichtung: 'rechts' }),
            el('gang', 400, 366, 200, 70, '#FFC24A', { ausrichtung: 'mitte' }),
            el('uhr', 704, 376, 276, 56, '#C8D2DC', { ausrichtung: 'rechts' })
        ] }
    ];

    // Fassungen im Format v3 mit Stil-Paket (erzeugt von tools/tacho_vorlagen_v3.js, nicht von Hand ändern)
    // V3-ANFANG
    var V3 = {"klassik":{"format":"panoptes-tacho-design","version":3,"basis":"klassik","hintergrund":{"art":"verlauf","farbe":"#1C1A17","farbe2":"#0B0B0A","richtung":"senkrecht","form":"kombi"},"elemente":[{"typ":"verlauf","x":0,"y":0,"b":1000,"h":70,"farbe":"#26231F","farbe2":"#1C1A17","richtung":"senkrecht"},{"typ":"flaeche","x":20,"y":85,"b":285,"h":285,"farbe":"#151412","ecken":100},{"typ":"ring","x":20,"y":85,"b":285,"h":285,"farbe":"#5E574E","dicke":5},{"typ":"flaeche","x":315,"y":20,"b":370,"h":370,"farbe":"#151412","ecken":100},{"typ":"ring","x":315,"y":20,"b":370,"h":370,"farbe":"#6E665B","dicke":6},{"typ":"flaeche","x":690,"y":95,"b":270,"h":270,"farbe":"#151412","ecken":100},{"typ":"ring","x":690,"y":95,"b":270,"h":270,"farbe":"#5E574E","dicke":5},{"typ":"linie","x":30,"y":384,"b":940,"h":6,"farbe":"#2E2A25","dicke":2},{"typ":"rund","wert":"leistung","x":20,"y":85,"b":285,"h":285,"farbe":"#EDE6D6","form":"nadel","min":-40,"max":160,"drehung":0,"akzent":"#E8792B","schrift":"normal","zahlen":true,"zone":120,"zonenfarbe":"#F0603A","stil":"metall","striche":"fein"},{"typ":"rund","wert":"tempo","x":315,"y":20,"b":370,"h":370,"farbe":"#F7F1E5","form":"nadel","min":0,"max":200,"drehung":0,"akzent":"#E8792B","schrift":"normal","zahlen":true,"zone":130,"zonenfarbe":"#F0603A","leuchten":1,"stil":"metall","striche":"fein"},{"typ":"rund","wert":"akku","x":690,"y":95,"b":270,"h":270,"farbe":"#EDE6D6","form":"nadel","min":0,"max":100,"drehung":0,"akzent":"#7FC8A9","schrift":"normal","zahlen":true,"stil":"metall","striche":"fein"},{"typ":"uhr","x":30,"y":14,"b":170,"h":48,"farbe":"#D2CABB","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"aussen","x":800,"y":14,"b":170,"h":48,"farbe":"#D2CABB","schrift":"normal","ausrichtung":"rechts"},{"typ":"text","x":30,"y":404,"b":120,"h":26,"farbe":"#A9A194","wort":"reichweite","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":162,"y":394,"b":140,"h":50,"farbe":"#E2DACB","schrift":"normal","ausrichtung":"links"},{"typ":"gang","x":440,"y":394,"b":120,"h":52,"farbe":"#F0A060","schrift":"normal","ausrichtung":"mitte"},{"typ":"modus","x":575,"y":404,"b":120,"h":30,"farbe":"#A9A194","schrift":"normal","ausrichtung":"links"},{"typ":"text","x":700,"y":404,"b":100,"h":26,"farbe":"#A9A194","wort":"kmstand","schrift":"normal","ausrichtung":"rechts"},{"typ":"zahl","wert":"kmstand","x":805,"y":394,"b":165,"h":50,"farbe":"#C9C1B2","schrift":"normal","ausrichtung":"rechts"}]},"sprint":{"format":"panoptes-tacho-design","version":3,"basis":"sprint","hintergrund":{"art":"farbe","farbe":"#0A0A0C","farbe2":"#0A0A0C","richtung":"senkrecht","form":"kombi"},"elemente":[{"typ":"flaeche","x":40,"y":30,"b":250,"h":400,"farbe":"#111115","ecken":0,"rand":2,"randfarbe":"#8A1A10","schraeg":6},{"typ":"flaeche","x":710,"y":30,"b":250,"h":400,"farbe":"#111115","ecken":0,"rand":2,"randfarbe":"#8A1A10","schraeg":-6},{"typ":"flaeche","x":320,"y":50,"b":360,"h":360,"farbe":"#111115","ecken":100},{"typ":"ring","x":310,"y":40,"b":380,"h":380,"farbe":"#2C2C34","dicke":4},{"typ":"rund","wert":"tempo","x":310,"y":40,"b":380,"h":380,"farbe":"#FFFFFF","form":"ring","min":0,"max":200,"drehung":0,"akzent":"#FFB020","schrift":"sport","zahlen":true,"zone":160,"zonenfarbe":"#FF4B3A","akzent2":"#FF2A1A","leuchten":2,"stil":"metall","striche":"fein"},{"typ":"text","x":40,"y":34,"b":200,"h":26,"farbe":"#FF8A7A","wort":"leistung","schrift":"schmal","ausrichtung":"links"},{"typ":"zahl","wert":"leistung","x":40,"y":64,"b":234,"h":96,"farbe":"#FFFFFF","schrift":"sport","ausrichtung":"links"},{"typ":"segmente","wert":"leistung","x":40,"y":170,"b":234,"h":40,"farbe":"#3A3A44","min":0,"max":150,"anzahl":12,"richtung":"waagrecht","luecke":30,"akzent":"#FFB020","akzent2":"#FF3B2A","leuchten":1},{"typ":"text","x":40,"y":236,"b":200,"h":26,"farbe":"#FF8A7A","wort":"reichweite","schrift":"schmal","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":40,"y":266,"b":234,"h":76,"farbe":"#FFFFFF","schrift":"sport","ausrichtung":"links"},{"typ":"uhr","x":40,"y":370,"b":234,"h":56,"farbe":"#C8C8D0","schrift":"schmal","ausrichtung":"links"},{"typ":"gang","x":730,"y":34,"b":110,"h":120,"farbe":"#FFD400","schrift":"sport","ausrichtung":"links","leuchten":1},{"typ":"modus","x":846,"y":74,"b":116,"h":44,"farbe":"#FFFFFF","schrift":"schmal","ausrichtung":"rechts"},{"typ":"text","x":730,"y":170,"b":120,"h":26,"farbe":"#FF8A7A","wort":"akku","schrift":"schmal","ausrichtung":"links"},{"typ":"zahl","wert":"akku","x":850,"y":160,"b":112,"h":46,"farbe":"#FFFFFF","schrift":"sport","ausrichtung":"rechts"},{"typ":"segmente","wert":"akku","x":730,"y":214,"b":232,"h":30,"farbe":"#3A3A44","min":0,"max":100,"anzahl":10,"richtung":"waagrecht","luecke":30,"akzent":"#34E07A","leuchten":1},{"typ":"limit","x":730,"y":318,"b":110,"h":110,"farbe":"#FFFFFF","schrift":"schmal"},{"typ":"symbol","x":850,"y":270,"b":40,"h":40,"farbe":"#FF8A7A","zeichen":"akkutemp","form":"frei","rahmen":0,"akzent":"#FF8A7A"},{"typ":"zahl","wert":"akkutemp","x":850,"y":318,"b":112,"h":60,"farbe":"#FFFFFF","schrift":"sport","ausrichtung":"rechts"}]},"mitternacht":{"format":"panoptes-tacho-design","version":3,"basis":"mitternacht","hintergrund":{"art":"farbe","farbe":"#000000","farbe2":"#000000","richtung":"senkrecht"},"elemente":[{"typ":"ring","x":445,"y":25,"b":110,"h":110,"farbe":"#24190E","dicke":2},{"typ":"zahl","wert":"tempo","x":290,"y":90,"b":420,"h":240,"farbe":"#D9963F","schrift":"schmal","ausrichtung":"mitte","leuchten":1},{"typ":"gang","x":450,"y":30,"b":100,"h":56,"farbe":"#B57E3A","schrift":"schmal","ausrichtung":"mitte"},{"typ":"segmente","wert":"leistung","x":380,"y":338,"b":240,"h":8,"farbe":"#3A2A18","min":0,"max":120,"anzahl":20,"richtung":"waagrecht","luecke":40,"akzent":"#B57E3A"},{"typ":"symbol","x":300,"y":368,"b":40,"h":40,"farbe":"#B57E3A","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#B57E3A"},{"typ":"zahl","wert":"akku","x":345,"y":360,"b":140,"h":56,"farbe":"#B57E3A","schrift":"schmal","ausrichtung":"links"},{"typ":"symbol","x":520,"y":368,"b":40,"h":40,"farbe":"#B57E3A","zeichen":"navi","form":"frei","rahmen":0,"akzent":"#B57E3A"},{"typ":"zahl","wert":"reichweite","x":565,"y":360,"b":160,"h":56,"farbe":"#B57E3A","schrift":"schmal","ausrichtung":"links"}]},"effizienz":{"format":"panoptes-tacho-design","version":3,"basis":"effizienz","hintergrund":{"art":"verlauf","farbe":"#0C1C15","farbe2":"#06100C","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":20,"y":20,"b":350,"h":260,"farbe":"#0F2219","ecken":14,"rand":2,"randfarbe":"#2A6A4C"},{"typ":"flaeche","x":690,"y":20,"b":290,"h":260,"farbe":"#0F2219","ecken":14,"rand":2,"randfarbe":"#2A6A4C"},{"typ":"flaeche","x":20,"y":284,"b":960,"h":150,"farbe":"#0D1E16","ecken":14,"rand":2,"randfarbe":"#2A6A4C"},{"typ":"symbol","x":36,"y":32,"b":40,"h":40,"farbe":"#5EE3A1","zeichen":"blatt","form":"frei","rahmen":0,"akzent":"#5EE3A1"},{"typ":"text","x":84,"y":38,"b":260,"h":28,"farbe":"#9BE8BA","wort":"verbrauch","schrift":"schmal","ausrichtung":"links"},{"typ":"verbrauch","x":30,"y":76,"b":330,"h":196,"farbe":"#E2F6EA","schrift":"normal","ausrichtung":"mitte","art":"beide"},{"typ":"zahl","wert":"tempo","x":380,"y":40,"b":300,"h":210,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"text","x":706,"y":34,"b":260,"h":28,"farbe":"#9BE8BA","wort":"reichweite","schrift":"schmal","ausrichtung":"rechts"},{"typ":"zahl","wert":"reichweite","x":700,"y":66,"b":270,"h":110,"farbe":"#9BE8BA","schrift":"normal","ausrichtung":"rechts"},{"typ":"modus","x":706,"y":196,"b":130,"h":56,"farbe":"#5EE3A1","schrift":"normal","ausrichtung":"links"},{"typ":"gang","x":840,"y":186,"b":130,"h":74,"farbe":"#E2F6EA","schrift":"normal","ausrichtung":"rechts"},{"typ":"text","x":40,"y":296,"b":300,"h":26,"farbe":"#5EE3A1","wort":"rekuperation","schrift":"schmal","ausrichtung":"links"},{"typ":"text","x":660,"y":296,"b":300,"h":26,"farbe":"#9BE8BA","wort":"leistung","schrift":"schmal","ausrichtung":"rechts"},{"typ":"balken","wert":"leistung","x":40,"y":328,"b":920,"h":30,"farbe":"#4E7A64","richtung":"waagrecht","min":-60,"max":120,"akzent":"#5EE3A1","leuchten":1},{"typ":"symbol","x":40,"y":372,"b":44,"h":44,"farbe":"#E2F6EA","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#E2F6EA"},{"typ":"zahl","wert":"akku","x":90,"y":366,"b":180,"h":60,"farbe":"#E2F6EA","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"leistung","x":400,"y":364,"b":200,"h":64,"farbe":"#E2F6EA","schrift":"normal","ausrichtung":"mitte"},{"typ":"uhr","x":750,"y":366,"b":200,"h":60,"farbe":"#B5D9C4","schrift":"normal","ausrichtung":"rechts"}]},"kartenblick":{"format":"panoptes-tacho-design","version":3,"basis":"kartenblick","hintergrund":{"art":"farbe","farbe":"#0C1118","farbe2":"#0C1118","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":0,"y":0,"b":266,"h":450,"farbe":"#111822","ecken":0},{"typ":"linie","x":266,"y":20,"b":4,"h":410,"farbe":"#24364A","dicke":2},{"typ":"flaeche","x":6,"y":62,"b":258,"h":176,"farbe":"#16202C","ecken":12,"rand":2,"randfarbe":"#2F4C6A"},{"typ":"uhr","x":10,"y":10,"b":140,"h":48,"farbe":"#C9D3DE","schrift":"schmal","ausrichtung":"links"},{"typ":"gang","x":160,"y":10,"b":100,"h":48,"farbe":"#FFFFFF","schrift":"schmal","ausrichtung":"rechts"},{"typ":"zahl","wert":"tempo","x":10,"y":62,"b":250,"h":172,"farbe":"#FFFFFF","schrift":"schmal","ausrichtung":"mitte"},{"typ":"symbol","x":14,"y":246,"b":30,"h":30,"farbe":"#C9D3DE","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#C9D3DE"},{"typ":"segmente","wert":"akku","x":52,"y":252,"b":140,"h":18,"farbe":"#3A4656","min":0,"max":100,"anzahl":10,"richtung":"waagrecht","luecke":30,"akzent":"#35D0E6"},{"typ":"zahl","wert":"akku","x":196,"y":242,"b":64,"h":36,"farbe":"#C9D3DE","schrift":"schmal","ausrichtung":"rechts"},{"typ":"navi","x":10,"y":286,"b":250,"h":160,"farbe":"#FFFFFF","schrift":"schmal","leuchten":1},{"typ":"karte","x":272,"y":14,"b":714,"h":422,"farbe":"#FFFFFF","blick":"fahrt","rahmen":3,"akzent":"#35D0E6"},{"typ":"limit","x":886,"y":28,"b":86,"h":86,"farbe":"#FFFFFF","schrift":"schmal"}]},"reise":{"format":"panoptes-tacho-design","version":3,"basis":"reise","hintergrund":{"art":"verlauf","farbe":"#111A28","farbe2":"#070B12","richtung":"senkrecht","form":"kombi"},"elemente":[{"typ":"verlauf","x":0,"y":0,"b":1000,"h":72,"farbe":"#1A2638","farbe2":"#111A28","richtung":"senkrecht"},{"typ":"linie","x":0,"y":70,"b":1000,"h":4,"farbe":"#2A3C55","dicke":2},{"typ":"flaeche","x":24,"y":80,"b":260,"h":260,"farbe":"#0C1320","ecken":100},{"typ":"ring","x":24,"y":80,"b":260,"h":260,"farbe":"#2F4766","dicke":3},{"typ":"flaeche","x":700,"y":80,"b":290,"h":190,"farbe":"#0E1626","ecken":14,"rand":2,"randfarbe":"#2F4766"},{"typ":"linie","x":24,"y":340,"b":952,"h":4,"farbe":"#22324A","dicke":2},{"typ":"symbol","x":24,"y":22,"b":32,"h":32,"farbe":"#C3D0E0","zeichen":"uhr","form":"frei","rahmen":0,"akzent":"#C3D0E0"},{"typ":"uhr","x":62,"y":14,"b":170,"h":50,"farbe":"#C3D0E0","schrift":"normal","ausrichtung":"links"},{"typ":"gang","x":440,"y":14,"b":100,"h":50,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"modus","x":550,"y":22,"b":140,"h":34,"farbe":"#6FD3FF","schrift":"normal","ausrichtung":"links"},{"typ":"symbol","x":760,"y":22,"b":32,"h":32,"farbe":"#C3D0E0","zeichen":"thermometer","form":"frei","rahmen":0,"akzent":"#C3D0E0"},{"typ":"zahl","wert":"aussen","x":800,"y":14,"b":176,"h":50,"farbe":"#C3D0E0","schrift":"normal","ausrichtung":"rechts"},{"typ":"rund","wert":"akku","x":24,"y":80,"b":260,"h":260,"farbe":"#EAF0F8","form":"ring","min":0,"max":100,"drehung":0,"akzent":"#3DD6A0","schrift":"normal","zahlen":true,"akzent2":"#6FD3FF","leuchten":1,"stil":"metall","striche":"fein"},{"typ":"zahl","wert":"tempo","x":310,"y":78,"b":380,"h":210,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"text","x":310,"y":300,"b":160,"h":28,"farbe":"#9FD8FF","wort":"reichweite","schrift":"normal","ausrichtung":"rechts"},{"typ":"zahl","wert":"reichweite","x":480,"y":288,"b":210,"h":50,"farbe":"#9FD8FF","schrift":"normal","ausrichtung":"links"},{"typ":"limit","x":710,"y":92,"b":110,"h":110,"farbe":"#FFFFFF","schrift":"normal"},{"typ":"navi","x":830,"y":86,"b":150,"h":176,"farbe":"#FFFFFF","schrift":"normal"},{"typ":"symbol","x":24,"y":372,"b":40,"h":40,"farbe":"#5EE3A1","zeichen":"blatt","form":"frei","rahmen":0,"akzent":"#5EE3A1"},{"typ":"verbrauch","x":70,"y":350,"b":250,"h":96,"farbe":"#C3D0E0","schrift":"normal","ausrichtung":"mitte","art":"gleitend"},{"typ":"symbol","x":360,"y":372,"b":40,"h":40,"farbe":"#C3D0E0","zeichen":"akkutemp","form":"frei","rahmen":0,"akzent":"#C3D0E0"},{"typ":"zahl","wert":"akkutemp","x":405,"y":362,"b":160,"h":60,"farbe":"#C3D0E0","schrift":"normal","ausrichtung":"links"},{"typ":"text","x":700,"y":358,"b":276,"h":24,"farbe":"#A9B6C6","wort":"kmstand","schrift":"normal","ausrichtung":"rechts"},{"typ":"zahl","wert":"kmstand","x":700,"y":388,"b":276,"h":48,"farbe":"#A9B6C6","schrift":"normal","ausrichtung":"rechts"}]},"lcd":{"format":"panoptes-tacho-design","version":3,"basis":"lcd","hintergrund":{"art":"verlauf","farbe":"#C2D2AE","farbe2":"#ADC096","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":6,"y":6,"b":988,"h":438,"farbe":"#8EA27A","ecken":10},{"typ":"flaeche","x":12,"y":12,"b":976,"h":426,"farbe":"#B8C9A2","ecken":6},{"typ":"linie","x":40,"y":300,"b":920,"h":6,"farbe":"#7D8E6A","dicke":3},{"typ":"uhr","x":40,"y":24,"b":200,"h":56,"farbe":"#16210F","schrift":"breit","ausrichtung":"links"},{"typ":"modus","x":560,"y":26,"b":200,"h":40,"farbe":"#16210F","schrift":"breit","ausrichtung":"rechts"},{"typ":"gang","x":780,"y":24,"b":180,"h":64,"farbe":"#16210F","schrift":"breit","ausrichtung":"rechts"},{"typ":"zahl","wert":"tempo","x":240,"y":70,"b":520,"h":230,"farbe":"#0E160A","schrift":"breit","ausrichtung":"mitte"},{"typ":"text","x":40,"y":312,"b":120,"h":24,"farbe":"#2A3820","wort":"akku","schrift":"breit","ausrichtung":"links"},{"typ":"segmente","wert":"akku","x":40,"y":340,"b":460,"h":30,"farbe":"#6E805C","min":0,"max":100,"anzahl":20,"richtung":"waagrecht","luecke":30,"akzent":"#1E2A16"},{"typ":"zahl","wert":"akku","x":520,"y":326,"b":140,"h":50,"farbe":"#16210F","schrift":"breit","ausrichtung":"links"},{"typ":"text","x":720,"y":312,"b":240,"h":24,"farbe":"#2A3820","wort":"reichweite","schrift":"breit","ausrichtung":"rechts"},{"typ":"zahl","wert":"reichweite","x":760,"y":336,"b":200,"h":50,"farbe":"#16210F","schrift":"breit","ausrichtung":"rechts"},{"typ":"text","x":40,"y":400,"b":130,"h":24,"farbe":"#2A3820","wort":"leistung","schrift":"breit","ausrichtung":"links"},{"typ":"zahl","wert":"leistung","x":175,"y":388,"b":170,"h":46,"farbe":"#16210F","schrift":"breit","ausrichtung":"links"},{"typ":"text","x":520,"y":400,"b":180,"h":24,"farbe":"#2A3820","wort":"kmstand","schrift":"breit","ausrichtung":"rechts"},{"typ":"zahl","wert":"kmstand","x":710,"y":390,"b":250,"h":44,"farbe":"#2A3820","schrift":"breit","ausrichtung":"rechts"}]},"familie":{"format":"panoptes-tacho-design","version":3,"basis":"familie","hintergrund":{"art":"farbe","farbe":"#13202E","farbe2":"#13202E","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":20,"y":20,"b":600,"h":410,"farbe":"#1F344A","ecken":22,"rand":3,"randfarbe":"#5AA9E6"},{"typ":"flaeche","x":640,"y":20,"b":340,"h":200,"farbe":"#1F4A3C","ecken":30,"rand":3,"randfarbe":"#5FD39A"},{"typ":"flaeche","x":640,"y":230,"b":340,"h":200,"farbe":"#4A3524","ecken":30,"rand":3,"randfarbe":"#F2A65A"},{"typ":"symbol","x":50,"y":40,"b":44,"h":44,"farbe":"#E1EAF2","zeichen":"tacho","form":"frei","rahmen":0,"akzent":"#E1EAF2"},{"typ":"text","x":102,"y":48,"b":220,"h":30,"farbe":"#E1EAF2","wort":"tempo","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"tempo","x":50,"y":86,"b":540,"h":250,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"uhr","x":50,"y":346,"b":250,"h":66,"farbe":"#E1EAF2","schrift":"normal","ausrichtung":"links"},{"typ":"gang","x":400,"y":346,"b":190,"h":66,"farbe":"#FFD27A","schrift":"normal","ausrichtung":"rechts"},{"typ":"symbol","x":664,"y":36,"b":44,"h":44,"farbe":"#FFFFFF","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#FFFFFF"},{"typ":"text","x":716,"y":44,"b":230,"h":30,"farbe":"#D8F2E6","wort":"akku","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"akku","x":660,"y":86,"b":300,"h":120,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"symbol","x":664,"y":246,"b":44,"h":44,"farbe":"#FFFFFF","zeichen":"auto","form":"frei","rahmen":0,"akzent":"#FFFFFF"},{"typ":"text","x":716,"y":254,"b":240,"h":30,"farbe":"#F7E2CC","wort":"reichweite","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":660,"y":296,"b":300,"h":120,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"}]},"deutlich":{"format":"panoptes-tacho-design","version":3,"basis":"deutlich","hintergrund":{"art":"farbe","farbe":"#000000","farbe2":"#000000","richtung":"senkrecht"},"elemente":[{"typ":"linie","x":680,"y":30,"b":8,"h":390,"farbe":"#FFFFFF","dicke":6},{"typ":"zahl","wert":"tempo","x":20,"y":30,"b":640,"h":330,"farbe":"#FFE500","schrift":"breit","ausrichtung":"mitte"},{"typ":"limit","x":740,"y":24,"b":200,"h":190,"farbe":"#FFFFFF","schrift":"breit"},{"typ":"symbol","x":706,"y":248,"b":56,"h":56,"farbe":"#FFFFFF","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#FFFFFF"},{"typ":"zahl","wert":"akku","x":770,"y":228,"b":210,"h":100,"farbe":"#FFFFFF","schrift":"breit","ausrichtung":"mitte"},{"typ":"text","x":706,"y":340,"b":274,"h":30,"farbe":"#FFFFFF","wort":"reichweite","schrift":"breit","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":706,"y":372,"b":274,"h":70,"farbe":"#FFFFFF","schrift":"breit","ausrichtung":"mitte"},{"typ":"gang","x":20,"y":366,"b":220,"h":76,"farbe":"#FFFFFF","schrift":"breit","ausrichtung":"links"},{"typ":"modus","x":260,"y":380,"b":300,"h":50,"farbe":"#FFE500","schrift":"breit","ausrichtung":"links"}]},"winter":{"format":"panoptes-tacho-design","version":3,"basis":"winter","hintergrund":{"art":"verlauf","farbe":"#0F2436","farbe2":"#071420","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":14,"y":140,"b":290,"h":300,"farbe":"#0D2032","ecken":16,"rand":2,"randfarbe":"#3B6E94"},{"typ":"flaeche","x":310,"y":280,"b":380,"h":160,"farbe":"#0D2032","ecken":16,"rand":2,"randfarbe":"#3B6E94"},{"typ":"flaeche","x":716,"y":24,"b":260,"h":260,"farbe":"#0A1B2A","ecken":100},{"typ":"ring","x":716,"y":24,"b":260,"h":260,"farbe":"#3B6E94","dicke":3},{"typ":"symbol","x":24,"y":32,"b":56,"h":56,"farbe":"#BFE6FF","zeichen":"thermometer","form":"frei","rahmen":0,"akzent":"#BFE6FF"},{"typ":"zahl","wert":"aussen","x":86,"y":16,"b":214,"h":106,"farbe":"#BFE6FF","schrift":"normal","ausrichtung":"links"},{"typ":"text","x":24,"y":150,"b":270,"h":26,"farbe":"#BFE6FF","wort":"reifendruck","schrift":"normal","ausrichtung":"mitte"},{"typ":"reifen","x":24,"y":178,"b":270,"h":256,"farbe":"#E6F4FF","schrift":"normal","form":"auto"},{"typ":"gang","x":450,"y":14,"b":100,"h":40,"farbe":"#BFE6FF","schrift":"normal","ausrichtung":"mitte"},{"typ":"zahl","wert":"tempo","x":320,"y":62,"b":360,"h":210,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"symbol","x":326,"y":292,"b":40,"h":40,"farbe":"#BFE6FF","zeichen":"akkutemp","form":"frei","rahmen":0,"akzent":"#BFE6FF"},{"typ":"text","x":372,"y":298,"b":300,"h":26,"farbe":"#BFE6FF","wort":"akkutemp","schrift":"normal","ausrichtung":"links"},{"typ":"segmente","wert":"akkutemp","x":326,"y":338,"b":348,"h":22,"farbe":"#2E5070","min":-20,"max":60,"anzahl":16,"richtung":"waagrecht","luecke":30,"akzent":"#7FD4FF","akzent2":"#FFB86B","leuchten":1},{"typ":"zahl","wert":"akkutemp","x":326,"y":372,"b":170,"h":60,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"links"},{"typ":"modus","x":500,"y":380,"b":174,"h":46,"farbe":"#BFE6FF","schrift":"normal","ausrichtung":"rechts"},{"typ":"rund","wert":"akku","x":716,"y":24,"b":260,"h":260,"farbe":"#EAF6FF","form":"ring","min":0,"max":100,"drehung":0,"akzent":"#7FD4FF","schrift":"normal","zahlen":true,"leuchten":1,"stil":"metall"},{"typ":"text","x":706,"y":294,"b":280,"h":26,"farbe":"#BFE6FF","wort":"reichweite","schrift":"normal","ausrichtung":"mitte"},{"typ":"zahl","wert":"reichweite","x":706,"y":322,"b":280,"h":78,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"mitte"},{"typ":"uhr","x":776,"y":404,"b":200,"h":40,"farbe":"#BFE6FF","schrift":"normal","ausrichtung":"rechts"}]},"ladestand":{"format":"panoptes-tacho-design","version":3,"basis":"ladestand","hintergrund":{"art":"verlauf","farbe":"#0F1B13","farbe2":"#07100A","richtung":"senkrecht","form":"kombi"},"elemente":[{"typ":"flaeche","x":300,"y":20,"b":410,"h":410,"farbe":"#0B160E","ecken":100},{"typ":"ring","x":300,"y":20,"b":410,"h":410,"farbe":"#2C5A3A","dicke":4},{"typ":"flaeche","x":14,"y":30,"b":280,"h":400,"farbe":"#0C1810","ecken":14,"rand":2,"randfarbe":"#2F6A44"},{"typ":"flaeche","x":706,"y":30,"b":280,"h":400,"farbe":"#0C1810","ecken":14,"rand":2,"randfarbe":"#2F6A44"},{"typ":"rund","wert":"akku","x":300,"y":20,"b":410,"h":410,"farbe":"#FFFFFF","form":"ring","min":0,"max":100,"drehung":0,"akzent":"#E0E84B","schrift":"normal","zahlen":true,"akzent2":"#4BE38A","leuchten":2,"stil":"metall","striche":"fein"},{"typ":"symbol","x":30,"y":44,"b":44,"h":44,"farbe":"#A8F0C4","zeichen":"stecker","form":"frei","rahmen":0,"akzent":"#A8F0C4"},{"typ":"text","x":84,"y":52,"b":200,"h":28,"farbe":"#A8F0C4","wort":"laden","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"leistung","x":30,"y":92,"b":250,"h":92,"farbe":"#A8F0C4","schrift":"normal","ausrichtung":"links"},{"typ":"text","x":30,"y":200,"b":250,"h":26,"farbe":"#D8EEDF","wort":"reichweite","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":30,"y":228,"b":250,"h":90,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"links"},{"typ":"symbol","x":30,"y":336,"b":40,"h":40,"farbe":"#D8EEDF","zeichen":"akkutemp","form":"frei","rahmen":0,"akzent":"#D8EEDF"},{"typ":"zahl","wert":"akkutemp","x":76,"y":328,"b":204,"h":52,"farbe":"#D8EEDF","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"kmstand","x":30,"y":388,"b":250,"h":36,"farbe":"#B5CDBD","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"tempo","x":716,"y":40,"b":260,"h":172,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"rechts"},{"typ":"gang","x":720,"y":222,"b":100,"h":60,"farbe":"#FFFFFF","schrift":"normal","ausrichtung":"links"},{"typ":"uhr","x":820,"y":222,"b":156,"h":60,"farbe":"#E2F2E8","schrift":"normal","ausrichtung":"rechts"},{"typ":"text","x":720,"y":302,"b":150,"h":26,"farbe":"#B5CDBD","wort":"aussen","schrift":"normal","ausrichtung":"links"},{"typ":"zahl","wert":"aussen","x":716,"y":330,"b":260,"h":56,"farbe":"#E2F2E8","schrift":"normal","ausrichtung":"rechts"},{"typ":"modus","x":716,"y":390,"b":260,"h":36,"farbe":"#B5CDBD","schrift":"normal","ausrichtung":"rechts"}]},"lotse":{"format":"panoptes-tacho-design","version":3,"basis":"lotse","hintergrund":{"art":"farbe","farbe":"#0A0F14","farbe2":"#0A0F14","richtung":"senkrecht"},"elemente":[{"typ":"flaeche","x":310,"y":10,"b":380,"h":345,"farbe":"#111A24","ecken":18,"rand":2,"randfarbe":"#3A4A5A"},{"typ":"linie","x":0,"y":270,"b":300,"h":4,"farbe":"#1E2A36","dicke":2},{"typ":"modus","x":20,"y":14,"b":200,"h":40,"farbe":"#C8D2DC","schrift":"schmal","ausrichtung":"links"},{"typ":"zahl","wert":"tempo","x":20,"y":60,"b":280,"h":200,"farbe":"#FFFFFF","schrift":"sport","ausrichtung":"mitte"},{"typ":"limit","x":95,"y":280,"b":130,"h":130,"farbe":"#FFFFFF","schrift":"schmal"},{"typ":"navi","x":320,"y":16,"b":360,"h":330,"farbe":"#FFFFFF","schrift":"schmal","leuchten":1},{"typ":"karte","x":704,"y":24,"b":276,"h":250,"farbe":"#FFFFFF","blick":"fahrt","rahmen":3,"akzent":"#FFC24A"},{"typ":"symbol","x":704,"y":290,"b":34,"h":34,"farbe":"#C8D2DC","zeichen":"akku","form":"frei","rahmen":0,"akzent":"#C8D2DC"},{"typ":"segmente","wert":"akku","x":746,"y":298,"b":234,"h":20,"farbe":"#3A4656","min":0,"max":100,"anzahl":10,"richtung":"waagrecht","luecke":30,"akzent":"#FFC24A"},{"typ":"zahl","wert":"akku","x":704,"y":330,"b":130,"h":50,"farbe":"#C8D2DC","schrift":"schmal","ausrichtung":"links"},{"typ":"zahl","wert":"reichweite","x":840,"y":330,"b":140,"h":50,"farbe":"#C8D2DC","schrift":"schmal","ausrichtung":"rechts"},{"typ":"gang","x":400,"y":366,"b":200,"h":70,"farbe":"#FFC24A","schrift":"schmal","ausrichtung":"mitte"},{"typ":"uhr","x":704,"y":390,"b":276,"h":50,"farbe":"#C8D2DC","schrift":"schmal","ausrichtung":"rechts"}]}};
    // V3-ENDE

    /** Die Galerie zeigt die v3-Fassung, wenn der Renderer v3 kann; sonst die Version 2. */
    function roh(v, version) {
        var v3 = version !== 2 && T.REGELN.VERSION_V3 === 3 && V3[v.name];
        if (v3) return JSON.parse(JSON.stringify(v3));
        return JSON.parse(JSON.stringify({ format: T.REGELN.FORMAT, version: T.REGELN.VERSION_FREI, basis: v.name,
            hintergrund: v.hintergrund, elemente: (v.deko || []).concat(v.elemente) }));
    }

    function tempoElement(v) {
        for (var i = 0; i < v.elemente.length; i++) if (v.elemente[i].wert === 'tempo') return v.elemente[i];
        return null;
    }

    /** Farbsatz für Leiste (Kamera/Video) und v1-Vorlage aus den Daten der Vorlage; Ziffern mindestens 4,5:1. */
    function thema(v) {
        var hg = v.hintergrund, t = tempoElement(v), bg1 = hg.art === 'verlauf' ? hg.farbe2 : hg.farbe;
        var fg = t && T.kontrast(t.farbe, hg.farbe) >= 4.5 && T.kontrast(t.farbe, bg1) >= 4.5 ? t.farbe
            : T.kontrast('#FFFFFF', bg1) >= T.kontrast('#000000', bg1) ? '#FFFFFF' : '#000000';
        var ring = t && t.akzent && T.kontrast(t.akzent, bg1) >= 4.5 ? t.akzent : fg;
        return { bg0: hg.farbe, bg1: bg1, fg: fg, dim: fg, leise: bg1, spur: bg1, ring: ring, ring2: ring, reku: ring,
            warn: fg, glanz: 0, ziffer: '700', kursiv: false, stil: 'glatt' };
    }

    var namen = [];
    VORLAGEN.forEach(function (v) {
        var geprueft = null;
        var ok = T.registriere(v.name, {
            arten: v.arten,
            thema: thema(v),
            frei: roh(v),
            zeichne: function (c, w, h, u, th, d, st, jetzt, H) {
                // erst hier prüfen: die Basis (Name der Vorlage) ist jetzt angemeldet
                if (!geprueft) geprueft = T.pruefeFrei(roh(v)).eigen;
                H.frei(c, w, h, geprueft, d, jetzt);
            }
        });
        if (ok) namen.push(v.name);
    });

    T.VORLAGEN = namen;
    /** Vorlage als Datei (geprüft wie beim Import), z. B. für „Als Datei sichern“ und tools/tacho_vorlagen.js. */
    T.vorlageDatei = function (name, version) {
        for (var i = 0; i < VORLAGEN.length; i++) if (VORLAGEN[i].name === name) return T.pruefeFrei(roh(VORLAGEN[i], version));
        return null;
    };
    T.vorlageArten = function (name) {
        for (var i = 0; i < VORLAGEN.length; i++) if (VORLAGEN[i].name === name) return VORLAGEN[i].arten.slice();
        return [];
    };
})();
