/**
 * Panoptes — Assistent: freies Sprechen einrichten, Diktat in „Frag Panoptes“ und KI-Vorschläge im Browser (agent/2).
 *
 *   Am Autobildschirm (nur dort lässt der Kern die Pfade zu):
 *     GET/POST /api/sprache/v1/assistent   Stand und Schalter {an, freigabe} · {fensterKofferraum} · {geraete}
 *     GET/POST /api/sprache/v1/cloud       Erkennung und Stimme (Einzelheiten: sprache-cloud.js auf der Seite System)
 *     POST     /api/sprache/v1/hoeren      Ton (16 kHz, höchstens 10 s) → Text;  /sprechen  Text → Ton
 *   Im Browser mit Vollzugriff: /api/genai/agent (Vertrag agent/2): die KI schlägt vor, ausgeführt wird erst nach „Ja“.
 *
 * Das Mikrofon geht nur nach einem Tipp auf, der Ton bleibt im Speicher. Kein Schlüssel kommt je hierher. ES5 (WebView 74).
 */
(function () {
    'use strict';
    var B = '/api/sprache/v1/';
    var NAMEN = { openai: 'OpenAI', anthropic: 'Anthropic', gemini: 'Google Gemini', minimax: 'MiniMax' };
    var RATE = 16000, MAX_MS = 10000;
    var stand = null, cloud = null, amAuto = false;

    function t(k, f, werte) {
        var r = window.BYD && BYD.i18n && BYD.i18n.t ? BYD.i18n.t('sprechen.' + k) : null;
        if (!r || r === 'sprechen.' + k) r = f;
        for (var w in (werte || {})) if (Object.prototype.hasOwnProperty.call(werte, w)) r = r.replace('{' + w + '}', werte[w]);
        return r;
    }
    function el(tag, klasse, text) {
        var e = document.createElement(tag);
        if (klasse) e.className = klasse;
        if (text != null) e.textContent = text;
        return e;
    }
    function knopf(text, art, tun) {
        var k = el('button', 'btn ' + (art || 'btn-secondary') + ' as-knopf', text);
        k.type = 'button';
        k.addEventListener('click', tun);
        return k;
    }
    function sprache() { return window.BYD && BYD.i18n && BYD.i18n.getLang ? String(BYD.i18n.getLang() || 'de') : 'de'; }

    function api(methode, pfad, body) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch(pfad, o).then(function (r) {
            return r.json().then(function (j) { return { status: r.status, j: j || {} }; },
                function () { return { status: r.status, j: {} }; });
        }, function () { return { status: 0, j: {} }; });
    }

    function fehlerText(x) {
        if (x.j && x.j.text) return x.j.text;
        var g = (x.j && x.j.grund) || '';
        if (g === 'cloud_aus') return t('f_cloud_aus', 'Dafür ist noch kein Anbieter eingeschaltet.');
        if (g === 'anbieter_schluessel') return t('f_schluessel', 'Der Anbieter lehnt den Schlüssel ab.');
        if (g === 'anbieter_limit' || g === 'bremse') return t('f_limit', 'Zu viele Anfragen. Bitte warte kurz.');
        if (g === 'vollzugriff_aus') return t('f_vollzugriff', 'Schalte zuerst „Vom Handy und PC aus komplett steuern“ ein.');
        if (g === 'freigabe_fehlt') return t('f_freigabe', 'Der KI-Anbieter hat sich geändert. Bitte sieh dir den Text noch einmal an.');
        if (x.status === 0 || g === 'netz') return t('f_netz', 'Keine Verbindung. Bitte versuch es noch einmal.');
        return t('f_allgemein', 'Das hat nicht geklappt.');
    }

    /** „anthropic|api.anthropic.com“ → „Anthropic (api.anthropic.com)“ */
    function zielName(z) {
        var p = String(z || '').split('|');
        var minimax = p[1] === 'api.minimax.io';
        var n = minimax ? 'MiniMax' : (NAMEN[p[0]] || '');
        return n ? n + (p[1] ? ' (' + p[1] + ')' : '') : (p[1] || '–');
    }

    // ---- Aufnahme und Wiedergabe

    /** Hört einmal zu (Ende nach dem Satz oder 10 s). Liefert Base64-PCM 16 kHz oder null (nichts gesagt). */
    function aufnehmen() {
        var Ctx = window.AudioContext || window.webkitAudioContext;
        if (!Ctx || !navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
            return { ende: Promise.reject(new Error('mikrofon')), stopp: function () {} };
        }
        var ctx = new Ctx();
        var fertig = null, vorbei = false;
        var strom = null, quelle = null, knoten = null, stumm = null, uhr = null;
        var daten = [], laenge = 0, rest = 0, grund = -1, laut = 0, still = 0, gesprochen = false;
        function zu() {
            if (uhr) window.clearTimeout(uhr);
            if (knoten) { knoten.onaudioprocess = null; try { knoten.disconnect(); } catch (e) { /* schon zu */ } }
            if (quelle) { try { quelle.disconnect(); } catch (e2) { /* schon zu */ } }
            if (strom) { var s = strom.getTracks(); for (var i = 0; i < s.length; i++) s[i].stop(); }
            try { ctx.close(); } catch (e3) { /* schon zu */ }
        }
        function schluss(abgebrochen) {
            if (vorbei) return;
            vorbei = true;
            zu();
            var ok = !abgebrochen && gesprochen && laenge > 0;
            var pcm = ok ? new Int16Array(laenge) : null, p = 0;
            for (var i = 0; i < daten.length; i++) { if (ok) { pcm.set(daten[i], p); p += daten[i].length; } daten[i].fill(0); }
            daten = [];
            fertig(ok ? base64(new Uint8Array(pcm.buffer)) : null);
        }
        var ende = new Promise(function (gut, schlecht) {
            fertig = gut;
            navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true }, video: false })
                .then(function (s) {
                    strom = s;
                    if (vorbei) { zu(); return; }
                    if (ctx.state === 'suspended') ctx.resume();
                    quelle = ctx.createMediaStreamSource(s);
                    knoten = ctx.createScriptProcessor(4096, 1, 1);
                    stumm = ctx.createGain();
                    stumm.gain.value = 0;
                    quelle.connect(knoten);
                    knoten.connect(stumm);
                    stumm.connect(ctx.destination);
                    var schritt = ctx.sampleRate / RATE;
                    knoten.onaudioprocess = function (e) {
                        if (vorbei) return;
                        var ein = e.inputBuffer.getChannelData(0), q = 0, i;
                        for (i = 0; i < ein.length; i++) q += ein[i] * ein[i];
                        // Auf 16 kHz: Mittelwert je Zielwert (reicht für Sprache)
                        var n = Math.floor((ein.length - rest) / schritt), aus = new Int16Array(Math.max(0, n));
                        for (i = 0; i < n; i++) {
                            var a = Math.floor(rest + i * schritt), b = Math.max(a + 1, Math.floor(rest + (i + 1) * schritt)), sum = 0, z = 0;
                            for (var k = a; k < b && k < ein.length; k++) { sum += ein[k]; z++; }
                            var w = z ? sum / z : 0;
                            aus[i] = Math.max(-32768, Math.min(32767, Math.round(w * 32767)));
                        }
                        rest = Math.max(0, rest + n * schritt - ein.length);
                        var platz = RATE * MAX_MS / 1000 - laenge;
                        if (aus.length > platz) aus = aus.slice(0, platz);
                        daten.push(aus);
                        laenge += aus.length;
                        // Satzende wie in der App (SprachStille): lauter als das laufende Grundgeräusch, dann 1,2 s still
                        var rms = Math.sqrt(q / ein.length) * 32767, ms = ein.length * 1000 / ctx.sampleRate;
                        var istLaut = grund >= 0 && rms > Math.max(250, grund * 2.2);
                        if (grund < 0 || rms < grund) grund = rms; else grund += (rms - grund) * (istLaut ? 0.01 : 0.1);
                        if (istLaut) { laut += ms; still = 0; if (laut >= 200) gesprochen = true; }
                        else { still += ms; if (!gesprochen && still >= 300) laut = 0; }
                        if ((gesprochen && still >= 1200) || platz <= 0) schluss(false);
                    };
                    uhr = window.setTimeout(function () { schluss(false); }, MAX_MS);
                }, function (e) { vorbei = true; zu(); schlecht(new Error(e && e.name === 'NotAllowedError' ? 'erlaubnis' : 'mikrofon')); })
                .catch(function () { vorbei = true; zu(); schlecht(new Error('mikrofon')); });
        });
        return { ende: ende, stopp: function (abbrechen) { schluss(!!abbrechen); } };
    }

    function base64(bytes) {
        var s = '';
        for (var i = 0; i < bytes.length; i += 8192) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
        return window.btoa(s);
    }

    var spieler = null;
    function stoppen() {
        if (!spieler) return;
        var s = spieler;
        spieler = null;
        s.aus = true;
        try { if (s.quelle) s.quelle.stop(); } catch (e) { /* schon zu Ende */ }
        try { s.ctx.close(); } catch (e2) { /* schon zu */ }
    }

    function abspielen(s, ton) {
        return new Promise(function (weiter) {
            if (s.aus || !ton || !ton.pcm) { weiter(); return; }
            var roh = window.atob(ton.pcm), n = roh.length >> 1;
            var puffer = s.ctx.createBuffer(1, Math.max(1, n), ton.rate), k = puffer.getChannelData(0);
            for (var i = 0; i < n; i++) {
                var v = roh.charCodeAt(2 * i) | (roh.charCodeAt(2 * i + 1) << 8);
                k[i] = (v > 32767 ? v - 65536 : v) / 32768;
            }
            s.quelle = s.ctx.createBufferSource();
            s.quelle.buffer = puffer;
            s.quelle.connect(s.ctx.destination);
            s.quelle.onended = weiter;
            s.quelle.start();
        });
    }

    /** Text ohne Auszeichnung in Stücke aus ganzen Sätzen (je höchstens 450 Zeichen), insgesamt höchstens 900. */
    function stuecke(text) {
        var klar = String(text || '').replace(/```[\s\S]*?```/g, ' ').replace(/[*_`#>|]+/g, '').replace(/\s+/g, ' ').trim().slice(0, 900);
        var saetze = klar.match(/[^.!?…]+(?:[.!?…]+(?=\s|$)|$|[.!?…]+)/g) || [], l = [], b = '';
        for (var i = 0; i < saetze.length; i++) {
            if (b && (b + saetze[i]).length > 450) { l.push(b.trim()); b = ''; }
            b += saetze[i];
            if (b.length >= 60) { l.push(b.trim().slice(0, 450)); b = ''; }
        }
        if (b.trim()) l.push(b.trim().slice(0, 450));
        return l;
    }

    /** Liest vor, Satz für Satz (der nächste lädt, während der vorige läuft). Löst mit einem Fehler-Ergebnis oder null auf. */
    function vorlesen(text) {
        stoppen();
        var Ctx = window.AudioContext || window.webkitAudioContext;
        var teile = stuecke(text);
        if (!Ctx || !teile.length) return Promise.resolve(null);
        var s = spieler = { ctx: new Ctx(), aus: false, quelle: null };
        if (s.ctx.state === 'suspended') s.ctx.resume();
        function laden(i) {
            return api('POST', B + 'sprechen', { text: teile[i], sprache: sprache() });
        }
        function weiter(i, geladen) {
            return geladen.then(function (x) {
                if (s.aus) return null;
                if (x.status !== 200) return x;
                var naechster = i + 1 < teile.length
                    ? new Promise(function (r) { window.setTimeout(r, 500); }).then(function () { return s.aus ? { status: 0, j: {} } : laden(i + 1); }) : null;
                return abspielen(s, x.j).then(function () { return naechster && !s.aus ? weiter(i + 1, naechster) : null; });
            });
        }
        return weiter(0, laden(0)).then(function (x) { if (spieler === s) stoppen(); return x; },
            function () { if (spieler === s) stoppen(); return { status: 0, j: {} }; });
    }

    // ---- Schnittstelle für „Frag Panoptes“ (genai.js)

    var lauf = null;
    window.PanoptesSprechen = {
        /** Diktat möglich: am Auto und Erkennung freigegeben. */
        diktatBereit: function () { return amAuto && !!(cloud && cloud.befehle && cloud.sttBereit); },
        stimmeBereit: function () { return amAuto && !!(cloud && cloud.befehle && cloud.ttsBereit); },
        hoertZu: function () { return !!lauf; },
        /** Einmal zuhören; Ergebnis {text} oder {fehler}. */
        diktieren: function () {
            stoppen();
            if (lauf) { lauf.stopp(false); return Promise.resolve({ text: '' }); }
            var a = lauf = aufnehmen();
            return a.ende.then(function (pcm) {
                lauf = null;
                if (!pcm) return { fehler: t('nichts_gehoert', 'Ich habe nichts gehört.') };
                return api('POST', B + 'hoeren', { rate: RATE, sprache: sprache(), pcm: pcm }).then(function (x) {
                    if (x.status !== 200) return { fehler: fehlerText(x) };
                    return x.j.text ? { text: x.j.text } : { fehler: t('nichts_gehoert', 'Ich habe nichts gehört.') };
                });
            }, function (e) {
                lauf = null;
                return { fehler: e && e.message === 'erlaubnis' ? t('kein_mikrofon', 'Das Mikrofon ist nicht erlaubt.')
                    : t('mikrofon_fehlt', 'Das Mikrofon ist gerade nicht frei.') };
            });
        },
        abbrechen: function () { if (lauf) { lauf.stopp(true); lauf = null; } stoppen(); },
        vorlesen: vorlesen,
        stuecke: stuecke
    };

    function melden() {
        if (window.GenAI && GenAI.status && GenAI.renderStatus) GenAI.renderStatus();
    }

    // ---- Reiter „Sprechen“ (nur am Autobildschirm bedienbar)

    function karte(titel, hilfe) {
        var k = el('div', 'card as-karte'), r = el('div', 'card-body');
        k.appendChild(r);
        r.appendChild(el('div', 'as-titel', titel));
        if (hilfe) r.appendChild(el('div', 'as-hilfe', hilfe));
        k.rumpf = r;
        return k;
    }

    function schalter(text, hilfe, an, tun) {
        var z = el('label', 'as-schalter');
        var c = el('input');
        c.type = 'checkbox';
        c.checked = !!an;
        c.addEventListener('change', function () { tun(c); });
        z.appendChild(c);
        var b = el('span');
        b.appendChild(el('strong', '', text));
        if (hilfe) b.appendChild(el('span', 'as-hilfe', hilfe));
        z.appendChild(b);
        return z;
    }

    /** Schalter „Sprachbefehle“ über den vorhandenen Weg der Einstellungen (mit etag). */
    function befehleSetzen(an) {
        return api('GET', '/api/einstellungen').then(function (x) {
            if (x.status !== 200) return x;
            return api('PUT', '/api/einstellungen', { etag: x.j.etag, werte: { 'sprache.befehle': an } }).then(function (r) {
                return r.status === 200 && r.j.ok !== true ? { status: 500, j: {} } : r;
            });
        });
    }

    var frei = null;   // offene Rückfrage („ki“ oder „minimax“)

    function zeichnen(box, meldung) {
        box.textContent = '';
        if (!amAuto) {
            box.appendChild(karte(t('titel', 'Frei sprechen'), t('nur_am_auto', 'Das stellst du am Bildschirm im Auto ein: Frag Panoptes → Sprechen.')));
            return;
        }
        var s = stand || {}, c = cloud || {};
        var meld = el('div', 'as-meldung', meldung || '');
        meld.setAttribute('aria-live', 'polite');
        function neu(text) { return laden().then(function () { zeichnen(box, text); }); }
        function senden(pfad, body, gut) {
            meld.textContent = '…';
            return api('POST', pfad, body).then(function (x) {
                if (x.status === 200) { frei = null; return neu(gut || t('gespeichert', 'Gespeichert.')); }
                return fehler(x);
            });
        }
        /** Eine Ablehnung muss man sehen, auch wenn der Schalter weiter unten steht. */
        function fehler(x) {
            return neu(fehlerText(x)).then(function () { var m = box.querySelector('.as-meldung'); if (m) m.scrollIntoView(false); });
        }

        // 1. Zustand und Hauptschalter
        var k1 = karte(t('titel', 'Frei sprechen'), t('lead',
            'Tippe auf „Sprechen“ und frag einfach. Eine KI antwortet. Auf Wunsch wird die Antwort vorgelesen.'));
        k1.rumpf.appendChild(schalter(t('befehle', 'Sprechen erlauben'),
            t('befehle_hilfe', 'Das Mikrofon hört nur, wenn du auf „Sprechen“ tippst.'), s.befehle, function (x) {
                befehleSetzen(x.checked).then(function (r) { if (r.status === 200) neu(t('gespeichert', 'Gespeichert.')); else fehler(r); });
            }));
        if (s.befehle) {
            if (!s.agentAn) {
                k1.rumpf.appendChild(el('div', 'as-hinweis', t('ki_fehlt', 'Für freie Fragen brauchst du eine KI mit eigenem Schlüssel.')));
                k1.rumpf.appendChild(knopf(t('ki_waehlen', 'KI einrichten'), 'btn-primary', function () { reiter('provider'); }));
            } else {
                k1.rumpf.appendChild(schalter(t('frei', 'Freie Fragen an die KI'), t('frei_hilfe', 'Aus: Es gehen nur die festen Sätze, auch ohne Internet.'),
                    s.an && s.freigegeben, function (x) {
                        if (x.checked) { frei = 'ki'; zeichnen(box); } else senden(B + 'assistent', { an: false });
                    }));
                if (s.an && !s.freigegeben) k1.rumpf.appendChild(el('div', 'as-hinweis', t('f_freigabe', 'Der KI-Anbieter hat sich geändert. Bitte sieh dir den Text noch einmal an.')));
                if (frei === 'ki') {
                    k1.rumpf.appendChild(rueckfrage(t('frei_frage', 'Deine Fragen und dazu passende Autodaten (Akku, Fahrten, Laden) gehen an {ziel}. Orte und Koordinaten bleiben im Auto, außer du nennst sie selbst.', { ziel: zielName(s.ziel) }),
                        function () { senden(B + 'assistent', { an: true, freigabe: s.ziel }); }, function () { frei = null; zeichnen(box); }));
                }
            }
        }
        k1.rumpf.appendChild(meld);
        box.appendChild(k1);
        if (!s.befehle) return;

        // 2. Verstehen – Denken – Antworten
        var k2 = karte(t('stufen', 'So läuft ein Gespräch'), t('stufen_hilfe', 'Fällt eine Stufe aus, gehen die anderen weiter: ohne Stimme liest du die Antwort, ohne Zuhören tippst du die Frage.'));
        function stufe(nr, name, wer, ok) {
            var z = el('div', 'as-stufe' + (ok ? ' is-ok' : ''));
            z.appendChild(el('span', 'as-nr', nr));
            var b = el('span');
            b.appendChild(el('strong', '', name));
            b.appendChild(el('span', 'as-hilfe', wer));
            z.appendChild(b);
            z.appendChild(el('span', 'as-ok', ok ? t('bereit', 'bereit') : t('fehlt', 'fehlt noch')));
            k2.rumpf.appendChild(z);
        }
        stufe('1', t('stufe_hoeren', 'Zuhören'), c.sttBereit ? NAMEN[c.stt] : t('offline', 'Ohne Internet (nur Deutsch und Englisch, ungenauer)'), !!c.sttBereit);
        stufe('2', t('stufe_denken', 'Verstehen'), s.agentAn ? zielName(s.ziel) : '–', !!s.bereit);
        stufe('3', t('stufe_stimme', 'Antwort vorlesen'), c.ttsBereit ? NAMEN[c.tts] : t('nur_text', 'Nur als Text'), !!c.ttsBereit);

        var allesMinimax = c.stt === 'minimax' && c.tts === 'minimax' && c.sttBereit && c.ttsBereit && c.verstehen && c.verstehen.minimax;
        if (!allesMinimax) {
            k2.rumpf.appendChild(knopf(t('minimax', 'Alles mit MiniMax'), 'btn-primary', function () { frei = 'minimax'; zeichnen(box); }));
            k2.rumpf.appendChild(el('div', 'as-hilfe', t('minimax_hilfe', 'Zuhören, Verstehen und Stimme mit einem einzigen Schlüssel.')));
        }
        if (frei === 'minimax') {
            if (!(c.schluesselGesetzt && c.schluesselGesetzt.minimax) || !(c.verstehen && c.verstehen.minimax)) {
                k2.rumpf.appendChild(el('div', 'as-hinweis', t('minimax_zuerst', 'Wähle zuerst unter „Anbieter“ MiniMax aus und trage dort deinen Schlüssel ein. Dann komm hierher zurück.')));
                k2.rumpf.appendChild(knopf(t('ki_waehlen', 'KI einrichten'), 'btn-primary', function () { frei = null; reiter('provider'); }));
            } else {
                k2.rumpf.appendChild(rueckfrage(t('minimax_frage', 'Achtung: Die Server von MiniMax stehen außerhalb der EU. Deine Stimme, deine Fragen, passende Autodaten und die Antworten gehen dorthin. Möchtest du das?'),
                    function () {
                        var f = (c.freigabe || []).slice(0);
                        if (f.indexOf('minimax') < 0) f.push('minimax');
                        meld.textContent = '…';
                        api('POST', B + 'cloud', { stt: 'minimax', tts: 'minimax', freigabe: f }).then(function (x) {
                            if (x.status !== 200) return fehler(x);
                            return senden(B + 'assistent', { an: true, freigabe: s.ziel }, t('minimax_an', 'Fertig. Tippe unten auf „Probe sprechen“.'));
                        });
                    }, function () { frei = null; zeichnen(box); }));
            }
        }
        k2.rumpf.appendChild(knopf(t('einzeln', 'Zuhören und Stimme einzeln wählen'), 'btn-secondary', function () { location.href = '/system#spracheCloud'; }));
        box.appendChild(k2);

        // 3. Probe
        var k3 = karte(t('probe', 'Ausprobieren'));
        var erg = el('div', 'as-meldung');
        erg.setAttribute('aria-live', 'polite');
        var sprich = knopf(t('probe_sprechen', 'Probe sprechen'), 'btn-secondary', function () {
            if (!c.sttBereit) { erg.textContent = t('probe_offline', 'Ohne Anbieter für das Zuhören probierst du es am Startbildschirm mit „Sprechen“.'); return; }
            erg.textContent = t('ich_hoere', 'Ich höre zu …');
            PanoptesSprechen.diktieren().then(function (r) {
                erg.textContent = r.text ? t('verstanden', 'Verstanden: „{text}“', { text: r.text }) : (r.fehler || '');
            });
        });
        var hoer = knopf(t('probe_hoeren', 'Probe hören'), 'btn-secondary', function () {
            if (!c.ttsBereit) { erg.textContent = t('f_cloud_aus', 'Dafür ist noch kein Anbieter eingeschaltet.'); return; }
            erg.textContent = '…';
            vorlesen(t('probe_text', 'Hallo! So klingt meine Stimme.')).then(function (x) { erg.textContent = x ? fehlerText(x) : ''; });
        });
        k3.rumpf.appendChild(sprich);
        k3.rumpf.appendChild(hoer);
        if (c.ttsBereit) k3.rumpf.appendChild(stimmen(c, erg, senden));
        k3.rumpf.appendChild(erg);
        box.appendChild(k3);

        // 4. Was die KI darf
        var k4 = karte(t('darf', 'Was die KI darf'), t('darf_hilfe',
            'Klima, Sitze und Sonnenrollo: immer erst nach deinem „Ja“. Musik: sofort. Aufsperren, Licht, Hupe, Wächter und Laden: hier nie.'));
        k4.rumpf.appendChild(schalter(t('fenster', 'Fenster und Kofferraum'), t('fenster_hilfe',
            'Nur mit einem Tipp auf „Ja“ am Bildschirm. Fenster auch während der Fahrt, der Kofferraum nur in P. Achte auf Hände und Kinder.'),
            s.fensterKofferraum, function (x) { senden(B + 'assistent', { fensterKofferraum: x.checked }); }));
        k4.rumpf.appendChild(schalter(t('geraete', 'KI darf auf meinen Geräten steuern'), s.vollzugriff
            ? t('geraete_hilfe', 'Gilt für dein Haupt-Handy und deinen PC mit Vollzugriff. Die KI schlägt nur vor, du tippst „Ja“. Fenster und Kofferraum dort nur im Stand.')
            : t('f_vollzugriff', 'Schalte zuerst „Vom Handy und PC aus komplett steuern“ ein.'),
            s.geraete, function (x) { senden(B + 'assistent', { geraete: x.checked }); }));
        box.appendChild(k4);

        // 5. Was wohin geht
        var k5 = karte(t('wohin', 'Was wohin geht'));
        var l = el('ul', 'as-liste');
        l.appendChild(el('li', '', t('wohin_stimme', 'Deine Stimme: {ziel}', { ziel: c.sttBereit ? NAMEN[c.stt] : t('bleibt', 'bleibt im Auto') })));
        l.appendChild(el('li', '', t('wohin_frage', 'Deine Frage und passende Autodaten: {ziel}', { ziel: s.bereit ? zielName(s.ziel) : t('bleibt', 'bleibt im Auto') })));
        l.appendChild(el('li', '', t('wohin_antwort', 'Die Antwort zum Vorlesen: {ziel}', { ziel: c.ttsBereit ? NAMEN[c.tts] : t('bleibt', 'bleibt im Auto') })));
        l.appendChild(el('li', '', t('wohin_orte', 'Genannte Orte werden beim Kartendienst gesucht. Über den Knopf „Sprechen“ gehen dein Standort und dein Zuhause nie an die KI.')));
        l.appendChild(el('li', '', t('wohin_chat', 'Für den Chat gilt zusätzlich, was unter „Deine Daten“ steht. Dort können Ortsnamen dabei sein.')));
        l.appendChild(el('li', '', t('wohin_ton', 'Ton wird nie gespeichert. Dein Schlüssel bleibt verschlüsselt im Auto.')));
        k5.rumpf.appendChild(l);
        box.appendChild(k5);
    }

    /** Stimme antippen: speichern und gleich anhören. */
    function stimmen(c, erg, senden) {
        var w = el('div');
        w.appendChild(knopf(t('stimme_waehlen', 'Andere Stimme wählen'), 'btn-secondary', function () {
            w.textContent = '';
            erg.textContent = '…';
            api('POST', B + 'modelle', { anbieter: c.tts, zweck: 'tts' }).then(function (x) {
                erg.textContent = x.status === 200 ? '' : fehlerText(x);
                var l = (x.j && x.j.stimmen) || [], jetzt = c.tts === 'minimax' ? c.minimaxStimme : c.openaiStimme;
                var wahl = el('select', 'as-wahl');
                wahl.setAttribute('aria-label', t('stimme_waehlen', 'Andere Stimme wählen'));
                for (var i = 0; i < l.length; i++) {
                    var o = el('option', '', l[i].name || l[i].id);
                    o.value = l[i].id;
                    wahl.appendChild(o);
                }
                if (!l.length) return;
                wahl.value = jetzt;
                wahl.addEventListener('change', function () {
                    var b = {};
                    b[c.tts === 'minimax' ? 'minimaxStimme' : 'openaiStimme'] = wahl.value;
                    senden(B + 'cloud', b, t('stimme_neu', 'Neue Stimme gespeichert. Tippe auf „Probe hören“.'));
                });
                w.appendChild(wahl);
            });
        }));
        return w;
    }

    function rueckfrage(text, ja, nein) {
        var r = el('div', 'as-rueckfrage');
        r.setAttribute('role', 'alertdialog');
        r.appendChild(el('div', '', text));
        r.appendChild(knopf(t('nein', 'Nein'), 'btn-secondary', nein));
        r.appendChild(knopf(t('ja', 'Ja'), 'btn-primary', ja));
        return r;
    }

    function reiter(id) { if (typeof window.OT_setActiveTab === 'function') window.OT_setActiveTab(id); window.scrollTo(0, 0); }

    function laden() {
        return Promise.all([api('GET', B + 'assistent'), api('GET', B + 'cloud')]).then(function (r) {
            amAuto = r[0].status === 200;
            stand = amAuto ? r[0].j : null;
            cloud = r[1].status === 200 ? r[1].j : null;
            melden();
        });
    }

    // ---- KI-Vorschläge im Browser mit Vollzugriff (Vertrag agent/2)

    function steuerKarte(box) {
        api('GET', '/api/genai/agent/werkzeuge').then(function (x) {
            if (x.status !== 200 || !x.j.steuern) return;
            var st = x.j.steuern;
            if (!st.an && st.grund !== 'ki_steuern_aus') return;
            box.hidden = false;
            box.textContent = '';
            var k = karte(t('b_titel', 'Auto mit der KI steuern'), st.an
                ? t('b_hilfe', 'Schreib, was passieren soll. Die KI schlägt es vor, und erst dein „Ja“ führt es aus.')
                : t('b_aus', 'Am Auto unter Frag Panoptes → Sprechen einschalten.'));
            box.appendChild(k);
            if (!st.an) return;
            var form = el('form', 'as-form'), feld = el('input', 'as-feld'), los = el('button', 'btn btn-primary as-knopf', t('b_los', 'Fragen'));
            feld.type = 'text';
            feld.maxLength = 1000;
            feld.placeholder = t('b_platz', 'Zum Beispiel: Mach das Klima an');
            feld.setAttribute('aria-label', t('b_titel', 'Auto mit der KI steuern'));
            los.type = 'submit';
            form.appendChild(feld);
            form.appendChild(los);
            k.rumpf.appendChild(form);
            var aus = el('div', 'as-antwort');
            aus.setAttribute('aria-live', 'polite');
            k.rumpf.appendChild(aus);
            var verlauf = '', nummer = 0;
            form.addEventListener('submit', function (e) {
                e.preventDefault();
                var text = feld.value.trim();
                if (!text || los.disabled) return;
                var n = ++nummer;
                los.disabled = true;
                aus.textContent = '…';
                api('POST', '/api/genai/agent', { vertrag: 'agent/2', text: text, sprache: sprache(), verlauf_id: verlauf }).then(function (r) {
                    los.disabled = false;
                    if (n !== nummer) return;
                    aus.textContent = '';
                    if (r.status !== 200) { aus.textContent = fehlerText(r); return; }
                    feld.value = '';
                    verlauf = r.j.verlauf_id || '';
                    if (r.j.antwort) aus.appendChild(el('div', '', r.j.antwort));
                    if (r.j.vorschlag) vorschlagKarte(aus, r.j.vorschlag);
                });
            });
        });
    }

    /** Frage und Inhalt als reiner Text; Ja sendet genau den fertigen Körper des Kerns, einmal. */
    function vorschlagKarte(aus, v) {
        var a = v.ausfuehren || {}, erledigt = false, uhr = null;
        if (v.schutz !== 'tipp' || a.methode !== 'POST' || !/^\/api\/[A-Za-z0-9\/._-]+$/.test(a.pfad || '')) return;
        var r = el('div', 'as-rueckfrage');
        r.setAttribute('role', 'alertdialog');
        r.appendChild(el('strong', '', v.frage || ''));
        if (v.inhalt && v.inhalt.length) {
            var l = el('ul', 'as-liste');
            for (var i = 0; i < v.inhalt.length; i++) l.appendChild(el('li', '', v.inhalt[i]));
            r.appendChild(l);
        }
        function zu(text) {
            erledigt = true;
            window.clearTimeout(uhr);
            r.textContent = text;
        }
        r.appendChild(knopf(t('nein', 'Nein'), 'btn-secondary', function () { if (!erledigt) zu(t('b_nein', 'Abgebrochen. Nichts wurde geändert.')); }));
        r.appendChild(knopf(t('ja', 'Ja'), 'btn-primary', function () {
            if (erledigt) return;
            zu('…');
            var koerper = {}, k = a.koerper || {};
            for (var f in k) if (Object.prototype.hasOwnProperty.call(k, f)) koerper[f] = k[f];
            koerper.agent_marke = v.marke;
            koerper.bestaetigt = true;
            api('POST', a.pfad, koerper).then(function (x) {
                var ok = x.status === 200 && x.j.success !== false && x.j.ok !== false;
                r.textContent = ok ? t('b_gesendet', 'Gesendet.') : (x.j.error && !x.j.text ? String(x.j.error) : fehlerText(x));
            });
        }));
        uhr = window.setTimeout(function () { if (!erledigt) zu(t('b_abgelaufen', 'Die Frage ist abgelaufen. Bitte frag noch einmal.')); }, (v.gueltig_s || 120) * 1000);
        aus.appendChild(r);
    }

    function boot() {
        var box = document.getElementById('assistentSprechen'), steuer = document.getElementById('kiSteuern');
        if (!box) return;
        laden().then(function () {
            zeichnen(box);
            if (!amAuto && steuer) steuerKarte(steuer);
        });
        // Zurück aus dem Reiter „Anbieter“: neuer Stand (z. B. Schlüssel eingetragen)
        document.addEventListener('click', function (e) {
            var k = e.target && e.target.closest ? e.target.closest('.bottom-tab[data-tab-target="sprechen"]') : null;
            if (k) laden().then(function () { zeichnen(box); });
        });
        document.addEventListener('visibilitychange', function () { if (document.hidden) window.PanoptesSprechen.abbrechen(); });
        if (window.BYD && BYD.i18n && BYD.i18n.onChange) BYD.i18n.onChange(function () { zeichnen(box); });
    }
    window.PanoptesSprechen.start = boot;
})();
