/* Rundgang 08.12. (V-8): Anzeigeformat wie gemeinsam/glossar.json -> format (de-AT, Europe/Vienna).
 * Eine Funktion statt toFixed()/eigener zahl() je Seite. ES5 (Chrome 74), ohne Intl: dessen de-AT-Daten unterscheiden
 * sich je WebView-Stand, die Pruefdaten nicht. Gleiches Verhalten wie util/Format.java; beide prueft FormatPruefdatenTest.
 * Zahl und Einheit sowie Tausender bei Zahlen mit geschuetztem Leerzeichen (U+00A0), Geld mit Punkt.
 * Gerundet halb weg von null. Global: window.PanoptesFormat.
 */
(function (w) {
    'use strict';
    var NBSP = ' ';
    var MONATE = ['Jänner', 'Februar', 'März', 'April', 'Mai', 'Juni', 'Juli', 'August', 'September',
        'Oktober', 'November', 'Dezember'];

    function gerundet(betrag, n) {
        // 1.005 -> "1.005e2" rechnet dezimal richtig, sonst Rueckfall auf die Multiplikation
        var s = String(betrag);
        var r = s.indexOf('e') < 0 ? Number(Math.round(Number(s + 'e' + n)) + 'e-' + n)
            : Math.round(betrag * Math.pow(10, n)) / Math.pow(10, n);
        return r.toFixed(n);
    }

    function gruppiert(wert, n, tausender) {
        if (typeof wert !== 'number' || !isFinite(wert)) return '–';
        n = Math.max(0, n || 0);
        var s = gerundet(Math.abs(wert), n);
        var teile = s.split('.');
        var ganz = teile[0], g = '';
        for (var i = 0; i < ganz.length; i++) {
            if (i > 0 && (ganz.length - i) % 3 === 0) g += tausender;
            g += ganz.charAt(i);
        }
        var istNull = /^[0.]+$/.test(s);
        return (wert < 0 && !istNull ? '-' : '') + g + (n > 0 ? ',' + teile[1] : '');
    }

    function zahl(wert, n) { return gruppiert(wert, n, NBSP); }
    function geld(euro) { return '€' + NBSP + gruppiert(euro, 2, '.'); }
    function prozent(wert, n) { return zahl(wert, n) + NBSP + '%'; }
    function einheit(wert, n, e) { return zahl(wert, n) + NBSP + e; }
    function reifendruck(kpa) { return einheit(kpa / 100, 1, 'bar'); }

    function zwei(x) { return x < 10 ? '0' + x : String(x); }

    /** Letzter Sonntag eines Monats, 01:00 UTC (EU-Sommerzeitregel). */
    function letzterSonntag(jahr, monat) {
        var t = Date.UTC(jahr, monat + 1, 0, 1, 0, 0);
        return t - new Date(t).getUTCDay() * 86400000;
    }

    /** Zerlegt einen Zeitpunkt (ms, Date oder ISO-Text) in Wiener Ortszeit. */
    function wien(t) {
        var ms = t instanceof Date ? t.getTime() : (typeof t === 'number' ? t : Date.parse(t));
        var j = new Date(ms).getUTCFullYear();
        var sommer = ms >= letzterSonntag(j, 2) && ms < letzterSonntag(j, 9);
        var d = new Date(ms + (sommer ? 2 : 1) * 3600000);
        return { j: d.getUTCFullYear(), m: d.getUTCMonth(), t: d.getUTCDate(), h: d.getUTCHours(), min: d.getUTCMinutes() };
    }

    function datum(t) { var z = wien(t); return zwei(z.t) + '.' + zwei(z.m + 1) + '.' + z.j; }
    function zeit(t) { var z = wien(t); return zwei(z.h) + ':' + zwei(z.min); }
    function datumZeit(t) { return datum(t) + ', ' + zeit(t); }
    function datumLang(t) { var z = wien(t); return z.t + '. ' + MONATE[z.m] + ' ' + z.j; }

    function dauer(minuten) {
        var m = Math.max(0, Math.round(minuten || 0)), h = Math.floor(m / 60), r = m % 60;
        if (h === 0) return r + NBSP + 'min';
        return r === 0 ? h + NBSP + 'h' : h + NBSP + 'h ' + r + NBSP + 'min';
    }

    w.PanoptesFormat = {
        zahl: zahl, geld: geld, prozent: prozent, einheit: einheit, reifendruck: reifendruck,
        datum: datum, zeit: zeit, datumZeit: datumZeit, datumLang: datumLang, dauer: dauer
    };
})(window);
