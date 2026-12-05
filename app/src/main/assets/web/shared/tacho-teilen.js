/**
 * Panoptes — 0.1.43.30 Tacho-Designs teilen und laden (Link, Kennung, QR aus der Tacho-Galerie).
 *
 * Reine Hilfen ohne Oberfläche; die Knöpfe stehen in tacho-gestalten.js („Design teilen“, „Aus Galerie laden“).
 * Dieselben Regeln gelten im Kern noch einmal (TachoTeilen.java, POST /api/tacho/eigen/link). Format unverändert:
 * panoptes-tacho-design Version 1, 2 oder 3, wie beim Datei-Import (ob v3 geht, entscheidet der Kern).
 *
 *   ziel(eingabe)        → { art: 'link', text } | { art: 'abruf', url, host } | { grund }
 *                          (pt1-Links: text nur bei unkomprimierten Blöcken, sonst null – dann entpackt der Kern)
 *   pruefeGeteilt(text)  → { ok: true, roh } | { ok: false, grund }   (streng: Ablehnung statt stillem Weglassen)
 *   teilLink(eigen)      → { link, ohneBild } | null (zu groß für einen QR-Code)
 *   ausAdresse(location) → Link oder Kennung aus ?tachoDesign=… bzw. #tachoDesign=… (lädt nie von selbst)
 *
 * ES5 (WebView 74 am Auto). Läuft auch in Node (Tests).
 */
(function (root) {
    'use strict';

    var ERLAUBTE_HOSTS = ['byd.serveone.at'];
    var GALERIE = '/tacho-galerie/';
    var DATEI = GALERIE + 'api/design/';
    var SEITE = GALERIE + 'd/';
    var ANKER = 'd=';
    // Gemeinsames Format mit dem Designer-Kit der Webseite: …/panoptes/designer/empfang/#pt1.<Base64url(Deflate ohne Kopf)>
    var EMPFANG = '/panoptes/designer/empfang/';
    var PT1 = 'pt1.';
    var FORMAT = 'panoptes-tacho-design';
    /** Lesbare Versionen. 3 (neue Elemente, 05.12.) – ob ein Auto sie kann, entscheidet dessen Kern (TachoEigen.pruefenText). */
    var VERSIONEN = [1, 2, 3];
    var MAX_ZEICHEN = 40000;
    var MAX_BILD = 24000;
    var MAX_TIEFE = 6;
    var MAX_LISTE = 200;
    var MAX_TEXT = 200;
    var MAX_EINGABE = Math.floor(MAX_ZEICHEN * 4 / 3) + 200;
    /** Längster geteilter Link (abgestimmt mit dem Designer-Kit), passt in einen gut scanbaren QR-Code. */
    var QR_MAX = 1800;
    var VERBOTEN = ['<', '>', '\\', '://', 'http', 'www.', 'javascript', 'vbscript', 'script', 'data:', 'file:', 'blob:',
        'url(', 'expression(', '@import', '&#', '%3c', '%3e', '{{', '${'];
    var VERBOTENE_SCHLUESSEL = ['__proto__', 'constructor', 'prototype'];
    var SCHLUESSEL = /^[A-Za-z0-9_]{1,32}$/;
    var KENNUNG = /^[a-z0-9]{6,32}$/;
    var BILD = /^data:image\/(jpeg|png);base64,([A-Za-z0-9+\/]+={0,2})$/;

    // ---- Base64 (UTF-8), ohne btoa/atob, damit es auch in Node gleich rechnet
    var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
    function utf8(s) {
        var b = [];
        for (var i = 0; i < s.length; i++) {
            var c = s.charCodeAt(i);
            if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
                var d = s.charCodeAt(i + 1);
                if (d >= 0xdc00 && d <= 0xdfff) { c = 0x10000 + ((c - 0xd800) << 10) + (d - 0xdc00); i++; }
            }
            if (c < 0x80) b.push(c);
            else if (c < 0x800) b.push(0xc0 | (c >> 6), 0x80 | (c & 63));
            else if (c < 0x10000) b.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
            else b.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
        }
        return b;
    }
    function ausUtf8(b) {
        var s = '';
        for (var i = 0; i < b.length;) {
            var c = b[i++], n;
            if (c < 0x80) n = c;
            else if (c >= 0xc0 && c < 0xe0) n = ((c & 31) << 6) | (b[i++] & 63);
            else if (c >= 0xe0 && c < 0xf0) { n = ((c & 15) << 12) | ((b[i] & 63) << 6) | (b[i + 1] & 63); i += 2; }
            else { n = ((c & 7) << 18) | ((b[i] & 63) << 12) | ((b[i + 1] & 63) << 6) | (b[i + 2] & 63); i += 3; }
            if (n >= 0x10000) { n -= 0x10000; s += String.fromCharCode(0xd800 + (n >> 10), 0xdc00 + (n & 1023)); }
            else s += String.fromCharCode(n);
        }
        return s;
    }
    function b64url(s) { return b64urlBytes(utf8(s)); }
    function b64urlBytes(b) {
        var o = '';
        for (var i = 0; i < b.length; i += 3) {
            var n = (b[i] << 16) | ((b[i + 1] || 0) << 8) | (b[i + 2] || 0);
            o += B64.charAt(n >> 18) + B64.charAt((n >> 12) & 63);
            if (i + 1 < b.length) o += B64.charAt((n >> 6) & 63);
            if (i + 2 < b.length) o += B64.charAt(n & 63);
        }
        return o.replace(/\+/g, '-').replace(/\//g, '_');
    }
    function bytesAusB64(s) {
        var b = [], bits = 0, wert = 0;
        for (var i = 0; i < s.length; i++) {
            var c = s.charAt(i);
            if (c === '=') break;
            var v = B64.indexOf(c);
            if (v < 0) return null;
            wert = (wert << 6) | v;
            bits += 6;
            if (bits >= 8) { bits -= 8; b.push((wert >> bits) & 255); }
        }
        return b;
    }
    function ausB64url(s) {
        if (!/^[A-Za-z0-9_-]+$/.test(s)) return null;
        var b = bytesAusB64(s.replace(/-/g, '+').replace(/_/g, '/'));
        return b ? ausUtf8(b) : null;
    }

    // ---- Deflate (RFC 1951) ohne Bibliothek: LZ77 mit festen Huffman-Codes schreiben; lesen: unkomprimiert und fest.
    // Dynamische Blöcke (z. B. von anderen Werkzeugen) entpackt der Kern (TachoTeilen.pt1).
    var LBASE = [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258];
    var LEXT = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0];
    var DBASE = [1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097,
        6145, 8193, 12289, 16385, 24577];
    var DEXT = [0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13];
    function stufe(basis, wert) { var i = 0; while (i + 1 < basis.length && basis[i + 1] <= wert) i++; return i; }

    function deflateFest(b) {
        var out = [], puffer = 0, anzahl = 0;
        function bits(v, n) {
            puffer |= v << anzahl;
            anzahl += n;
            while (anzahl >= 8) { out.push(puffer & 255); puffer >>>= 8; anzahl -= 8; }
        }
        function huff(code, n) { var r = 0; for (var i = 0; i < n; i++) { r = (r << 1) | (code & 1); code >>= 1; } bits(r, n); }
        function zeichen(v) {
            if (v < 144) huff(0x30 + v, 8);
            else if (v < 256) huff(0x190 + v - 144, 9);
            else if (v < 280) huff(v - 256, 7);
            else huff(0xc0 + v - 280, 8);
        }
        var kopf = {}, i = 0, n = b.length;
        function merke(q) {
            if (q + 2 >= n) return;
            var k = b[q] + ',' + b[q + 1] + ',' + b[q + 2];
            (kopf[k] || (kopf[k] = [])).push(q);
        }
        bits(1, 1);   // letzter Block
        bits(1, 2);   // feste Huffman-Codes
        while (i < n) {
            var best = 0, abstand = 0;
            if (i + 2 < n) {
                var liste = kopf[b[i] + ',' + b[i + 1] + ',' + b[i + 2]];
                for (var j = liste ? liste.length - 1 : -1, v = 0; j >= 0 && v < 32; j--, v++) {
                    var p = liste[j], d = i - p;
                    if (d > 32768) break;
                    var l = 0;
                    while (l < 258 && i + l < n && b[p + l] === b[i + l]) l++;
                    if (l > best) { best = l; abstand = d; if (l === 258) break; }
                }
            }
            if (best >= 3) {
                var li = stufe(LBASE, best), di = stufe(DBASE, abstand);
                zeichen(257 + li);
                bits(best - LBASE[li], LEXT[li]);
                huff(di, 5);
                bits(abstand - DBASE[di], DEXT[di]);
                for (var q = 0; q < best; q++) merke(i + q);
                i += best;
            } else {
                zeichen(b[i]);
                merke(i);
                i++;
            }
        }
        zeichen(256);
        if (anzahl > 0) out.push(puffer & 255);
        return out;
    }

    /** Entpacken (unkomprimierte und feste Blöcke), höchstens max Bytes; sonst null. */
    function inflateRoh(b, max) {
        var pos = 0, bit = 0, o = [];
        function einBit() {
            if (pos >= b.length) throw new Error('ende');
            var v = (b[pos] >> bit) & 1;
            if (++bit === 8) { bit = 0; pos++; }
            return v;
        }
        function mehr(n) { var v = 0; for (var i = 0; i < n; i++) v |= einBit() << i; return v; }
        function symbol() {
            var c = 0;
            for (var len = 1; len <= 9; len++) {
                c = (c << 1) | einBit();
                if (len === 7 && c <= 23) return c + 256;
                if (len === 8 && c >= 0x30 && c <= 0xbf) return c - 0x30;
                if (len === 8 && c >= 0xc0 && c <= 0xc7) return c - 0xc0 + 280;
                if (len === 9 && c >= 0x190) return c - 0x190 + 144;
            }
            throw new Error('code');
        }
        try {
            for (var letzter = 0; !letzter;) {
                letzter = einBit();
                var typ = mehr(2);
                if (typ === 0) {
                    if (bit) { bit = 0; pos++; }
                    var n = b[pos] | (b[pos + 1] << 8), nn = b[pos + 2] | (b[pos + 3] << 8);
                    if ((n ^ 0xffff) !== nn || pos + 4 + n > b.length) return null;
                    for (var k = 0; k < n; k++) o.push(b[pos + 4 + k]);
                    pos += 4 + n;
                } else if (typ === 1) {
                    for (;;) {
                        var s = symbol();
                        if (s < 256) o.push(s);
                        else if (s === 256) break;
                        else {
                            var li = s - 257;
                            if (li > 28) return null;
                            var len2 = LBASE[li] + mehr(LEXT[li]);
                            var dc = 0;
                            for (var z = 0; z < 5; z++) dc = (dc << 1) | einBit();
                            if (dc > 29) return null;
                            var d = DBASE[dc] + mehr(DEXT[dc]);
                            if (d > o.length) return null;
                            for (var m = 0; m < len2; m++) o.push(o[o.length - d]);
                        }
                        if (o.length > max) return null;
                    }
                } else return null;
                if (o.length > max) return null;
            }
        } catch (x) { return null; }
        return o;
    }

    /** pt1-Code ohne Kern lesen; null, wenn es nicht geht (dann entpackt der Kern). */
    function ausPt1(code) {
        if (!/^[A-Za-z0-9_-]+$/.test(code)) return null;
        var b = bytesAusB64(code.replace(/-/g, '+').replace(/_/g, '/'));
        var o = b ? inflateRoh(b, MAX_ZEICHEN * 3) : null;
        return o ? ausUtf8(o) : null;
    }
    function pt1Ziel(code) {
        if (!code || !/^[A-Za-z0-9_-]+$/.test(code)) return { grund: 'link_ungueltig' };
        return { art: 'link', text: ausPt1(code), pt1: true, host: 'link' };
    }

    function bildOk(s) {
        if (s.length > MAX_BILD) return false;
        var m = BILD.exec(s);
        if (!m) return false;
        var b = bytesAusB64(m[2].substring(0, 16));
        if (!b) return false;
        if (m[1] === 'png') {
            var sig = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
            for (var i = 0; i < sig.length; i++) if (b[i] !== sig[i]) return false;
            return true;
        }
        return b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff;
    }

    /** true, wenn irgendwo etwas steht, das in einem geteilten Design nichts verloren hat (wie TachoTeilen.verboten). */
    function verboten(o, tiefe, schluessel, oben) {
        if (tiefe > MAX_TIEFE) return true;
        if (o === null || typeof o === 'number' || typeof o === 'boolean') return false;
        if (typeof o === 'string') {
            if (oben && schluessel === 'bild') return o !== '' && !bildOk(o);
            if (o.length > MAX_TEXT) return true;
            for (var i = 0; i < o.length; i++) {
                var c = o.charCodeAt(i);
                if (c < 0x20 || c === 0x7f || (c >= 0x80 && c < 0xa0) || c === 0x2028 || c === 0x2029) return true;
            }
            var k = o.toLowerCase();
            for (var v = 0; v < VERBOTEN.length; v++) if (k.indexOf(VERBOTEN[v]) >= 0) return true;
            return false;
        }
        if (Object.prototype.toString.call(o) === '[object Array]') {
            if (o.length > MAX_LISTE) return true;
            for (var a = 0; a < o.length; a++) if (verboten(o[a], tiefe + 1, null, false)) return true;
            return false;
        }
        if (typeof o === 'object') {
            for (var key in o) {
                if (!Object.prototype.hasOwnProperty.call(o, key)) continue;
                if (!SCHLUESSEL.test(key) || VERBOTENE_SCHLUESSEL.indexOf(key.toLowerCase()) >= 0 || key.indexOf('__') === 0) return true;
                if (verboten(o[key], tiefe + 1, key, tiefe === 0)) return true;
            }
            return false;
        }
        return true;
    }

    /** Hat der Text Schlüssel __proto__? JSON.parse legt ihn als eigene Eigenschaft an; for…in sieht ihn trotzdem nicht immer. */
    function protoImText(text) { return /"\s*(__proto__|constructor|prototype)\s*"\s*:/i.test(text); }

    function pruefeGeteilt(text) {
        if (typeof text !== 'string' || !text.replace(/\s+/g, '')) return { ok: false, grund: 'kein_design' };
        if (text.length > MAX_ZEICHEN) return { ok: false, grund: 'zu_gross' };
        var o;
        try { o = JSON.parse(text); } catch (x) { return { ok: false, grund: 'kein_design' }; }
        if (!o || typeof o !== 'object' || Object.prototype.toString.call(o) === '[object Array]') return { ok: false, grund: 'kein_design' };
        if (protoImText(text) || verboten(o, 0, null, true)) return { ok: false, grund: 'verboten' };
        if (o.format !== FORMAT || VERSIONEN.indexOf(o.version) < 0) return { ok: false, grund: 'kein_design' };
        return { ok: true, roh: o };
    }

    function abruf(host, kennung) { return { art: 'abruf', url: 'https://' + host + DATEI + kennung + '.json', host: host }; }

    /** Eingabe → Ziel, wie TachoTeilen.ziel. */
    function ziel(eingabe) {
        if (typeof eingabe !== 'string') return { grund: 'leer' };
        var s = eingabe.replace(/^\s+|\s+$/g, '');
        if (!s) return { grund: 'leer' };
        if (s.length > MAX_EINGABE) return { grund: 'zu_gross' };
        var klein = s.toLowerCase();
        var kennung = klein.indexOf('tg-') === 0 ? klein.substring(3) : klein;
        if (KENNUNG.test(kennung)) return abruf(ERLAUBTE_HOSTS[0], kennung);
        if (s.indexOf(PT1) === 0) return pt1Ziel(s.substring(PT1.length));
        if (/[^\x21-\x7e]|\\/.test(s)) return { grund: 'link_ungueltig' };
        if (klein.indexOf('https://') !== 0) return { grund: klein.indexOf(':') >= 0 ? 'kein_https' : 'link_ungueltig' };
        var rest = s.substring(8);
        var anker = null, h = rest.indexOf('#');
        if (h >= 0) { anker = rest.substring(h + 1); rest = rest.substring(0, h); }
        if (rest.indexOf('?') >= 0) return { grund: 'link_ungueltig' };
        var sl = rest.indexOf('/');
        var autor = sl >= 0 ? rest.substring(0, sl) : rest;
        var pfad = sl >= 0 ? rest.substring(sl) : '';
        if (autor.indexOf('@') >= 0) return { grund: 'link_ungueltig' };
        var host = autor.toLowerCase(), port = '';
        var dp = host.lastIndexOf(':');
        if (dp >= 0) { port = host.substring(dp + 1); host = host.substring(0, dp); }
        if (ERLAUBTE_HOSTS.indexOf(host) < 0) return { grund: 'host_nicht_erlaubt' };
        if (dp >= 0 && port !== '443') return { grund: 'link_ungueltig' };
        if (pfad.indexOf('..') >= 0 || pfad.indexOf('//') >= 0 || pfad.indexOf('%') >= 0) return { grund: 'link_ungueltig' };
        if (pfad === EMPFANG || pfad === EMPFANG + 'index.html') {
            if (anker === null || anker.indexOf(PT1) !== 0) return { grund: 'link_ungueltig' };
            return pt1Ziel(anker.substring(PT1.length));
        }
        if (pfad === GALERIE || pfad === GALERIE + 'index.html') {
            if (anker === null || anker.indexOf(ANKER) !== 0) return { grund: 'link_ungueltig' };
            var text = ausB64url(anker.substring(ANKER.length));
            if (text === null) return { grund: 'link_ungueltig' };
            return { art: 'link', text: text, host: 'link' };
        }
        var k;
        if (pfad.indexOf(SEITE) === 0) {
            k = pfad.substring(SEITE.length).replace(/\/$/, '');
            return KENNUNG.test(k) ? abruf(host, k) : { grund: 'link_ungueltig' };
        }
        if (pfad.indexOf(DATEI) === 0 && /\.json$/.test(pfad)) {
            k = pfad.substring(DATEI.length, pfad.length - 5);
            if (KENNUNG.test(k)) return abruf(host, k);
        }
        return { grund: 'link_ungueltig' };
    }

    function pt1Link(eigen) {
        return 'https://' + ERLAUBTE_HOSTS[0] + EMPFANG + '#' + PT1 + b64urlBytes(deflateFest(utf8(JSON.stringify(eigen))));
    }
    /**
     * Link mit dem Design im Anker (kein Server nötig), Format pt1 wie das Designer-Kit (abgestimmt 05.12.):
     * …/panoptes/designer/empfang/#pt1.<Base64url(Deflate)>. Das Bild kommt nie in den Link; über QR_MAX: null (dann Datei).
     */
    function teilLink(eigen) {
        if (!eigen || typeof eigen !== 'object') return null;
        var o = JSON.parse(JSON.stringify(eigen)), ohneBild = !!o.bild;
        delete o.bild;
        var link = pt1Link(o);
        return link.length <= QR_MAX ? { link: link, ohneBild: ohneBild } : null;
    }

    /** Link oder Kennung aus der Adresse der Seite (?tachoDesign=… oder #tachoDesign=…). Lädt nie von selbst. */
    function ausAdresse(loc) {
        if (!loc) return null;
        var teile = [String(loc.search || '').replace(/^\?/, ''), String(loc.hash || '').replace(/^#/, '')];
        for (var i = 0; i < teile.length; i++) {
            var paare = teile[i].split('&');
            for (var j = 0; j < paare.length; j++) {
                var p = paare[j];
                if (p.indexOf('tachoDesign=') !== 0) continue;
                var w;
                try { w = decodeURIComponent(p.substring(12)); } catch (x) { return null; }
                return w && w.length <= MAX_EINGABE ? w : null;
            }
        }
        return null;
    }

    var api = {
        ERLAUBTE_HOSTS: ERLAUBTE_HOSTS.slice(),
        GALERIE_URL: 'https://' + ERLAUBTE_HOSTS[0] + GALERIE,
        QR_MAX: QR_MAX,
        ziel: ziel,
        pruefeGeteilt: pruefeGeteilt,
        teilLink: teilLink,
        ausAdresse: ausAdresse,
        b64url: b64url,
        pt1Link: pt1Link,
        ausPt1: ausPt1,
        ausB64url: ausB64url
    };
    if (typeof module === 'object' && module && module.exports) module.exports = api;
    if (root) root.PanoptesTachoTeilen = api;
})(typeof window !== 'undefined' ? window : null);
