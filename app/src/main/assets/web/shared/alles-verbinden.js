/*
 * 0.1.43.28 „Alles verbinden“ (03.12.2026): ein Knopf für Handy, EV-Cockpit und Home Assistant.
 * Karte #allesVerbinden in system.html (Gruppe Verbindungen). Kern: /api/kopplung/buendel (KopplungsBuendelApiHandler).
 * - Haken je Gerät, empfohlenes Rechte-Paket, unter „Rechte ändern“ änderbar.
 * - Am Auto: der Knopf ist die Bestätigung, QR und Codes kommen sofort.
 * - Am PC (Login): Prüfzahl, Erlauben am Auto, dann einmal abholen.
 * - Ein gemeinsamer Link #k= (v2, c = Handy-Code, g = Codes für Cockpit und Home Assistant), darunter je Gerät sein Code.
 * Nie Codes in localStorage, nie in der Adresszeile.
 */
(function () {
    'use strict';
    var BASIS = '/api/kopplung/buendel';
    var NAMEN = { handy: ['allesVerbinden.handy', 'Handy'], cockpit: ['allesVerbinden.cockpit', 'EV-Cockpit'],
        homeassistant: ['allesVerbinden.ha', 'Home Assistant'] };
    var HINWEIS = {
        handy: ['allesVerbinden.handy_hinweis', 'Panoptes-App: QR-Code scannen. iPhone: den Link im Browser öffnen.'],
        cockpit: ['allesVerbinden.cockpit_hinweis', 'Im EV-Cockpit unter Erweitert ins Feld „Kopplungs-Code oder Link“ eintragen.'],
        homeassistant: ['allesVerbinden.ha_hinweis', 'In Home Assistant: Integration Panoptes hinzufügen und den Link oder Code ins Feld „Code oder Link aus Panoptes“ einfügen.']
    };

    function t(k, f, v) { return window.PanoptesShell ? PanoptesShell.tr(k, f, v) : f; }
    function esc(x) { var d = document.createElement('div'); d.textContent = x == null ? '' : String(x); return d.innerHTML; }
    function el(id) { return document.getElementById(id); }
    function json(r) { return r.json().catch(function () { return {}; }).then(function (d) { d._status = r.status; return d; }); }

    /** Wort + Erklärung je Recht: dieselben Texte wie „Gekoppelte Geräte“. */
    function recht(k) {
        var w = {
            klima: ['system.handy_wort_klima', 'Klima'], zusperren: ['system.handy_wort_zusperren', 'Zusperren'],
            push: ['system.handy_wort_push', 'Mitteilungen'], web: ['system.handy_wort_web', 'Weboberfläche'],
            route: ['system.handy_wort_route', 'Route'], update: ['system.handy_wort_update', 'Update'],
            kamera: ['system.handy_wort_kamera', 'Kamera'], standbild: ['system.fremd_wort_standbild', 'Standbild bei Ereignis'],
            ereignisclip: ['system.handy_wort_ereignisclip', 'Unfall-Clips'], protokoll: ['system.handy_wort_protokoll', 'Protokoll'],
            dateien: ['dateien.recht_wort', 'Dateien'], tacho: ['system.handy_wort_tacho', 'Tacho'],
            launcher: ['system.recht_wort_launcher', 'Launcher'], einstellungen: ['system.handy_wort_einstellungen', 'Einstellungen'],
            geraete: ['system.fremd_wort_geraete', 'Smarte Geräte']
        }[k];
        return w ? t(w[0], w[1]) : k;
    }

    var Alles = {
        arten: null, ref: null, timer: null, poll: null, warte: null, amAuto: false,

        init: function () {
            var self = this, karte = el('allesVerbinden');
            if (!karte) return;
            fetch(BASIS + '/arten', { cache: 'no-store' }).then(function (r) {
                if (!r.ok) throw new Error('http ' + r.status);
                return r.json();
            }).then(function (d) {
                self.arten = d.arten || [];
                self.amAuto = !!d.amAuto;
                self.planerKonto = !!d.planerKonto;
                self.zeichneWahl();
                karte.style.display = '';
                if (self.amAuto) self.warteSchleife();
            }, function () { karte.style.display = 'none'; });
            el('allesKnopf').onclick = function () { self.start(); };
        },

        zeichneWahl: function () {
            var self = this, box = el('allesWahl');
            box.innerHTML = '';
            this.arten.forEach(function (a) {
                var name = t(NAMEN[a.art][0], NAMEN[a.art][1]);
                var std = a.standard || [], schon = Number(a.vorhanden) || 0;
                var zeile = document.createElement('div');
                zeile.className = 'alles-zeile';
                // Schon verbunden: nicht vorangehakt, nur das Fehlende anbieten (03.12.)
                zeile.innerHTML = '<label class="alles-haken"><input type="checkbox" data-alles-art="' + esc(a.art) + '"'
                    + (!schon ? ' checked' : '') + '> <b>' + esc(name) + '</b>'
                    + (schon ? ' <span class="alles-ok ja">✓ ' + esc(t('allesVerbinden.schon', 'schon verbunden')) + '</span>' : '') + '</label>'
                    + (schon ? '<div class="sys-note">' + esc(t('allesVerbinden.schon_text', 'Nur anhaken, wenn ein weiteres Gerät dieser Art dazukommen soll.')) + '</div>' : '')
                    + '<div class="sys-note alles-paket" data-alles-paket="' + esc(a.art) + '"></div>'
                    // Cockpit desselben Planer-Kontos holt seinen Code selbst ab (03.12.)
                    + (a.art === 'cockpit' && self.planerKonto ? '<label class="sys-note" style="display:flex;gap:10px;align-items:center;">'
                        + '<input type="checkbox" id="allesUeberPlaner" checked> '
                        + esc(t('allesVerbinden.ueber_planer', 'Über mein Planer-Konto zustellen: das Cockpit holt sich die Verbindung selbst')) + '</label>' : '')
                    + '<details class="alles-rechte"><summary>' + esc(t('allesVerbinden.rechte_aendern', 'Rechte ändern')) + '</summary>'
                    + a.erlaubt.map(function (k) {
                        return '<label class="sys-note" style="display:flex;gap:10px;align-items:center;"><input type="checkbox" data-alles-recht="'
                            + esc(k) + '" data-art="' + esc(a.art) + '"' + (std.indexOf(k) >= 0 ? ' checked' : '') + '> ' + esc(recht(k)) + '</label>';
                    }).join('') + '</details>';
                box.appendChild(zeile);
            });
            box.addEventListener('change', function () { self.paketText(); });
            this.paketText();
        },

        /** „Empfohlen: Klima, Zusperren …“ bzw. „Nur lesen“ unter jedem Haken. */
        paketText: function () {
            var self = this;
            this.arten.forEach(function (a) {
                var r = self.gewaehlt(a.art), p = document.querySelector('[data-alles-paket="' + a.art + '"]');
                if (!p) return;
                var std = (a.standard || []).slice().sort().join(',') === r.slice().sort().join(',');
                p.textContent = (r.length ? r.map(recht).join(', ') : t('allesVerbinden.nur_lesen', 'Nur lesen'))
                    + (std ? ' · ' + t('allesVerbinden.empfohlen', 'empfohlen') : '');
            });
        },

        gewaehlt: function (art) {
            return Array.prototype.slice.call(document.querySelectorAll('[data-alles-recht][data-art="' + art + '"]'))
                .filter(function (x) { return x.checked; }).map(function (x) { return x.getAttribute('data-alles-recht'); });
        },

        start: function () {
            var self = this, geraete = {}, knopf = el('allesKnopf');
            Array.prototype.forEach.call(document.querySelectorAll('[data-alles-art]'), function (c) {
                if (c.checked) geraete[c.getAttribute('data-alles-art')] = self.gewaehlt(c.getAttribute('data-alles-art'));
            });
            if (!Object.keys(geraete).length) { this.fehler(t('allesVerbinden.leer', 'Bitte mindestens ein Gerät anhaken.')); return; }
            knopf.disabled = true;
            this.fehler('');
            var up = el('allesUeberPlaner'), ueberPlaner = !!(geraete.cockpit && up && up.checked);
            this.adresse().then(function (adresse) {
                return fetch(BASIS, { method: 'POST', headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ geraete: geraete, cockpitUeberPlaner: ueberPlaner, adresse: adresse || undefined }) });
            }).then(json).then(function (d) {
                    if (!d.ok) throw new Error(d.error || 'fehler');
                    self.ref = d.ref;
                    if (d.status === 'bereit') self.bereit(d);
                    else self.wartet(d);
                }).catch(function () {
                    self.fehler(t('allesVerbinden.fehler', 'Das hat nicht geklappt. Bitte noch einmal versuchen.'));
                }).then(function () { knopf.disabled = false; });
        },

        /** PC: Prüfzahl zeigen und auf das Erlauben am Auto warten. */
        wartet: function (d) {
            var self = this, out = el('allesAus');
            out.style.display = '';
            out.innerHTML = '<div class="alles-pruef"><div class="sys-name">' + esc(t('allesVerbinden.am_auto', 'Jetzt am Auto bestätigen')) + '</div>'
                + '<div class="sys-note">' + esc(t('allesVerbinden.am_auto_text', 'Am Bildschirm im Auto erscheint eine Rückfrage. Erlaube sie nur, wenn dort dieselbe Prüfzahl steht.')) + '</div>'
                + '<div class="alles-zahl">' + esc(d.pruefzahl) + '</div><div class="sys-note" id="allesUhr"></div>' + self.abbruchKnopf() + '</div>';
            this.uhr(Number(d.gueltigBis), true);
            clearInterval(this.poll);
            this.poll = setInterval(function () { self.stand(); }, 2000);
        },

        stand: function () {
            var self = this;
            if (!this.ref) return;
            fetch(BASIS + '/' + this.ref, { cache: 'no-store' }).then(json).then(function (s) {
                if (s.codes) { self.bereit(s); return; }
                if (['abgelehnt', 'abgelaufen', 'unbekannt', 'abgebrochen', 'gesperrt'].indexOf(s.status) >= 0) {
                    self.ende(s.status);
                    return;
                }
                if (s.geraete) self.haken(s.geraete);
                if (s.planer) self.planerStand(s.planer);
            }, function () { });
        },

        /** Codes da: gemeinsamer QR + Link, darunter je Gerät Code, Hinweis und Stand. Codes nur im Speicher der Seite. */
        bereit: function (d) {
            var self = this, out = el('allesAus'), codes = d.codes || {};
            out.style.display = '';
            var html = '<div class="sys-name">' + esc(t('allesVerbinden.fertig', 'Jetzt an jedem Gerät anmelden')) + '</div>'
                + '<div class="sys-note">' + esc(t('allesVerbinden.fertig_text', 'Ein QR-Code für alles. Jedes Gerät nimmt nur seinen eigenen Code und bekommt eine eigene Verbindung, die du einzeln trennen kannst.')) + '</div>'
                + '<div id="allesQr" style="margin:12px 0;"></div>'
                + '<div class="sys-note" id="allesLinkBox" style="display:none;word-break:break-all;"><span>' + esc(t('allesVerbinden.link', 'Oder diesen Link öffnen bzw. einfügen:')) + '</span> <a id="allesLink" href="#" rel="noopener"></a></div>'
                + '<div class="alles-codes">';
            Object.keys(codes).forEach(function (art) {
                var n = NAMEN[art] || [art, art], h = HINWEIS[art] || ['', ''];
                html += '<div class="alles-code" data-alles-stand="' + esc(art) + '"><div><b>' + esc(t(n[0], n[1])) + '</b> <span class="alles-ok" data-alles-ok="' + esc(art) + '">'
                    + esc(t('allesVerbinden.offen', 'wartet')) + '</span></div>'
                    + '<div class="alles-wert">' + esc(codes[art]) + '</div><div class="sys-note">' + esc(t(h[0], h[1])) + '</div>'
                    + (art === 'cockpit' ? '<div class="sys-note" data-alles-planer></div>' : '') + '</div>';
            });
            out.innerHTML = html + '</div><div class="sys-note" id="allesUhr"></div>' + this.abbruchKnopf();
            this.zeigeQr(codes, d);
            if (d.planer) this.planerStand(d.planer);
            this.uhr(Number(d.gueltigBis) || (Date.now() + 600000));
            clearInterval(this.poll);
            this.poll = setInterval(function () { self.stand(); }, 3000);
        },

        abbruchKnopf: function () {
            return '<div class="sys-actions" style="justify-content:flex-start;"><button class="btn" type="button" onclick="AllesVerbinden.abbrechen()">'
                + esc(t('allesVerbinden.abbrechen', 'Abbrechen, alle Codes ungültig machen')) + '</button></div>';
        },

        abbrechen: function () {
            var self = this;
            if (!this.ref) return;
            fetch(BASIS + '/' + this.ref + '/abbrechen', { method: 'POST' }).then(json).then(function () { self.ende('abgebrochen'); });
        },

        ende: function (status) {
            clearInterval(this.poll); clearInterval(this.timer);
            var text = {
                abgelehnt: t('allesVerbinden.abgelehnt', 'Am Auto abgelehnt.'),
                abgebrochen: t('allesVerbinden.abgebrochen', 'Abgebrochen. Alle Codes dieses Vorgangs sind ungültig.'),
                gesperrt: t('allesVerbinden.gesperrt', 'Zu viele falsche Codes. Alle Codes dieses Vorgangs sind ungültig.')
            }[status] || t('allesVerbinden.abgelaufen', 'Abgelaufen. Bei Bedarf noch einmal „Alles verbinden“.');
            el('allesAus').innerHTML = '<div class="sys-warn">' + esc(text) + '</div>';
        },

        /** Cockpit über das Planer-Konto: zugestellt, kein Konto, abgelehnt, Netz. */
        planerStand: function (st) {
            var x = document.querySelector('[data-alles-planer]');
            if (!x) return;
            x.textContent = {
                zustellen: t('allesVerbinden.planer_zustellen', 'Wird über dein Planer-Konto zugestellt …'),
                abgelegt: t('allesVerbinden.planer_abgelegt', 'Liegt in deinem Planer-Konto bereit. Das Cockpit verbindet sich beim nächsten Start selbst.'),
                kein_konto: t('allesVerbinden.planer_fehlt', 'Kein Planer-Konto verbunden. Bitte den Code im Cockpit eintragen.'),
                abgelehnt: t('allesVerbinden.planer_fehler', 'Konnte nicht über das Planer-Konto zugestellt werden. Bitte den Code im Cockpit eintragen.'),
                netz: t('allesVerbinden.planer_fehler', 'Konnte nicht über das Planer-Konto zugestellt werden. Bitte den Code im Cockpit eintragen.')
            }[st] || '';
        },

        haken: function (g) {
            Object.keys(g).forEach(function (art) {
                var x = document.querySelector('[data-alles-ok="' + art + '"]');
                if (!x) return;
                var ok = g[art] === 'verbunden';
                x.textContent = ok ? '✓ ' + t('allesVerbinden.verbunden', 'verbunden') : t('allesVerbinden.offen', 'wartet');
                x.classList.toggle('ja', ok);
            });
        },

        /** Gemeinsamer Link: QR v2 wie system.html qrV2 (c = Handy-Code), dazu g = {cockpit, homeassistant}. */
        link: function (codes, basis, br, einmal, grund) {
            var j = { v: 2 };
            if (codes.handy) j.c = codes.handy;
            if (basis) j.u = [basis];
            if (codes.handy && br && br.ein && br.p && br.a) j.b = { p: br.p, a: br.a };
            if (j.b && einmal) j.b.z = einmal;
            if (codes.handy && !(j.b && j.b.z)) j.bruecke = grund === 'kein_internet' ? 'kein_internet' : 'aus';
            var g = {};
            if (codes.cockpit) g.cockpit = codes.cockpit;
            if (codes.homeassistant) g.homeassistant = codes.homeassistant;
            if (Object.keys(g).length) j.g = g;
            var b64 = btoa(unescape(encodeURIComponent(JSON.stringify(j)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
            return ((br && br.qrBasis) || 'https://byd.serveone.at/p/') + '#k=' + b64;
        },

        adresse: function () {
            if (window.Kopplung && typeof Kopplung.adresse === 'function') return Kopplung.adresse();
            var h = location.hostname;
            return Promise.resolve(h && h !== '127.0.0.1' && h !== 'localhost' && h !== '::1' ? location.origin : null);
        },

        zeigeQr: function (codes, d) {
            var self = this;
            var br = fetch('/api/bruecke', { cache: 'no-store' }).then(function (r) { return r.ok ? r.json() : null; }, function () { return null; });
            Promise.all([this.adresse(), br]).then(function (x) {
                var link = self.link(codes, x[0], x[1], d.brueckeEinmal, d.brueckeEinmalGrund);
                var a = el('allesLink'), lb = el('allesLinkBox');
                if (a && lb) { a.href = link; a.textContent = link; lb.style.display = ''; }
                var box = el('allesQr');
                if (box && typeof window.qrcode === 'function') {
                    try {
                        var q = window.qrcode(0, 'M');
                        q.addData(link);
                        q.make();
                        box.innerHTML = '<div style="display:inline-block;background:#fff;padding:10px;border-radius:12px;">' + q.createSvgTag(4, 0) + '</div>';
                    } catch (e) { }
                }
            });
        },

        uhr: function (bis, warten) {
            var self = this;
            clearInterval(this.timer);
            function tick() {
                var rest = Math.max(0, Math.round((bis - Date.now()) / 1000)), u = el('allesUhr');
                if (!u) { clearInterval(self.timer); return; }
                if (rest <= 0) {
                    clearInterval(self.timer); clearInterval(self.poll);
                    var q = el('allesQr'); if (q) q.innerHTML = '';
                    Array.prototype.forEach.call(document.querySelectorAll('.alles-wert'), function (w) { w.textContent = '–'; });
                    var lb = el('allesLinkBox'); if (lb) lb.style.display = 'none';
                    u.textContent = t('allesVerbinden.abgelaufen', 'Abgelaufen. Bei Bedarf noch einmal „Alles verbinden“.');
                    return;
                }
                var z = { m: Math.floor(rest / 60), s: ('0' + (rest % 60)).slice(-2) };
                u.textContent = warten ? t('allesVerbinden.warte_zeit', 'Noch {m}:{s} Zeit zum Bestätigen am Auto.', z)
                    : t('allesVerbinden.gueltig', 'Noch {m}:{s} gültig, jeder Code nur einmal.', z);
            }
            tick();
            this.timer = setInterval(tick, 1000);
        },

        /** Am Auto: wartet ein Bündel vom PC? Dann Prüfzahl + Erlauben/Ablehnen (falls das Overlay nicht kam). */
        warteSchleife: function () {
            var self = this;
            function frage() {
                if (document.hidden) return;
                fetch(BASIS + '/wartend', { cache: 'no-store' }).then(json).then(function (d) { self.zeigeAnfrage(d && d.buendel); }, function () { });
            }
            frage();
            this.warte = setInterval(frage, 3000);
        },

        zeigeAnfrage: function (b) {
            var self = this, box = el('allesAnfrage');
            if (!box) return;
            if (!b) { box.style.display = 'none'; box.innerHTML = ''; return; }
            if (box.getAttribute('data-ref') === b.ref && box.style.display !== 'none') return;
            box.setAttribute('data-ref', b.ref);
            var namen = (b.arten || []).map(function (a) {
                var n = a === 'cockpit' && b.cockpitUeberPlaner ? ['allesVerbinden.cockpit_planer', 'Cockpit deines Planer-Kontos']
                    : (NAMEN[a] || [a, a]), r = (b.rechte && b.rechte[a]) || [];
                return t(n[0], n[1]) + ' (' + (r.length ? r.map(recht).join(', ') : t('allesVerbinden.nur_lesen', 'Nur lesen')) + ')';
            }).join(', ');
            box.style.display = '';
            box.innerHTML = '<div class="sys-name">' + esc(t('allesVerbinden.anfrage', 'Verbinden vom PC: {geraete}', { geraete: namen })) + '</div>'
                + '<div class="sys-note">' + esc(t('allesVerbinden.anfrage_text', 'Nur erlauben, wenn am PC dieselbe Prüfzahl steht.')) + '</div>'
                + '<div class="alles-zahl">' + esc(b.pruefzahl) + '</div>'
                + '<div class="sys-actions"><button class="btn" type="button" data-alles-entscheid="ablehnen">' + esc(t('allesVerbinden.ablehnen', 'Ablehnen')) + '</button>'
                + '<button class="btn btn-primary" type="button" data-alles-entscheid="erlauben">' + esc(t('allesVerbinden.erlauben', 'Erlauben')) + '</button></div>';
            Array.prototype.forEach.call(box.querySelectorAll('[data-alles-entscheid]'), function (k) {
                k.onclick = function () {
                    fetch(BASIS + '/' + b.ref + '/' + k.getAttribute('data-alles-entscheid'), { method: 'POST' }).then(json).then(function (d) {
                        box.innerHTML = '<div class="sys-note">' + esc(d.ok ? (k.getAttribute('data-alles-entscheid') === 'erlauben'
                            ? t('allesVerbinden.entschieden', 'Erlaubt. Der PC zeigt jetzt die Codes.') : t('allesVerbinden.abgelehnt', 'Am Auto abgelehnt.')) :t('allesVerbinden.fehler', 'Das hat nicht geklappt. Bitte noch einmal versuchen.')) + '</div>';
                        setTimeout(function () { self.zeigeAnfrage(null); }, 4000);
                    });
                };
            });
        },

        fehler: function (m) {
            var f = el('allesFehler');
            if (!f) return;
            f.textContent = m || '';
            f.style.display = m ? '' : 'none';
        }
    };

    window.AllesVerbinden = Alles;
    if (document.readyState !== 'loading') Alles.init(); else document.addEventListener('DOMContentLoaded', function () { Alles.init(); });
})();
