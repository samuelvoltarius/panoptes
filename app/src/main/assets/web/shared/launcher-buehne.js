/**
 * 0.1.43.30 Panoptes Launcher, Vorlage „Bühne“: Fahrzeug aus dem Modellkatalog auf einer beleuchteten Drehbühne.
 *
 * - Renderer und Modell kommen aus ev-card-3d.js (gleicher Katalog, gleiche SHA-256-Prüfung, kein Netz-Download).
 *   Diese Datei setzt nur die Bühne dazu: dunkle Drehscheibe, Lichtring in der Akzentfarbe, weiches Bodenlicht.
 * - Wischen dreht das Auto (mit kurzem Nachlauf); die langsame Leerlauf-Drehung ist abschaltbar (drehen=0).
 * - Leistung (Surf: wenig RAM): gezeichnet wird nur, wenn sich etwas bewegt, höchstens mit `fps` Bildern/s
 *   (Standard 20, höchstens 30, per setTimeout statt Dauerschleife); im Hintergrund (document.hidden, pause(true) vom
 *   Launcher, Kachel nicht sichtbar) wird gar nicht gezeichnet. Kein WebGL, zu wenig Speicher, Shader-Fehler oder kein
 *   Modell in 20 s → Titel „fehler“, der Launcher zeigt dann das Fahrzeugbild.
 * - Live-Zustand: window.buehne.zustand({tueren:{lf:true,…}, fenster:{vl:true,…}, laedt:true}) setzt Leuchtpunkte an
 *   offene Türen/Klappen/Fenster und lässt den Ring beim Laden grün atmen. Nur belegte Werte; Modelle haben keine
 *   getrennten Teile, darum Punkte statt bewegter Türen (ehrlich statt geraten).
 *
 * ES5 (BYD-WebView), keine Daten außer Modell, Lackfarbe, Akzent, Drehen, Bildrate aus der Adresse.
 */
(function (root) {
    'use strict';

    var q = {};
    (root.location.search || '').replace(/^\?/, '').split('&').forEach(function (t) {
        var i = t.indexOf('=');
        if (i > 0) q[decodeURIComponent(t.slice(0, i))] = decodeURIComponent(t.slice(i + 1));
    });

    var HEX = /^#[0-9A-Fa-f]{6}$/;
    var modell = /^[a-z0-9_-]{1,40}$/.test(q.modell || '') ? q.modell : null;
    var farbe = HEX.test(q.farbe || '') ? q.farbe : '#E8E8EC';
    var akzent = HEX.test(q.akzent || '') ? q.akzent : '#5FD6E6';
    var drehen = q.drehen !== '0';
    var fps = Math.max(5, Math.min(30, parseInt(q.fps, 10) || 20));

    /** Bühnenmaße in Modell-Einheiten: das Auto wird auf diese Länge gebracht, die Scheibe ist etwas größer. */
    var LAENGE = 2.0;
    var RADIUS = 1.32;
    var START_WINKEL = Math.PI + 0.75;      // Front schräg zum Betrachter
    var LEERLAUF = 0.16;                    // rad/s, langsam
    var LEERLAUF_NACH_MS = 6000;            // nach dem letzten Wischen
    var LADE_GRUEN = '#B5F23D';
    var OFFEN_FARBE = '#FFC266';

    var fertig = false;
    function melde(t) { if (!fertig) { fertig = true; document.title = t; } }

    function webglOk() {
        try {
            var c = document.createElement('canvas');
            var gl = root.WebGLRenderingContext && (c.getContext('webgl') || c.getContext('experimental-webgl'));
            if (!gl) return false;
            var ext = gl.getExtension('WEBGL_lose_context');
            if (ext) ext.loseContext();
            return true;
        } catch (e) { return false; }
    }

    var api = { zustand: function () {}, pause: function () {} };
    root.buehne = api;

    if (!modell || typeof root.SurfMateEvCard3D !== 'function' || !webglOk()
            || (navigator.deviceMemory && navigator.deviceMemory < 1)) {
        melde('fehler');
        return;
    }

    var canvas = document.getElementById('auto');
    var karte = new root.SurfMateEvCard3D(canvas, { view: 'three-quarter' });
    var T = null, teller = null, ring = null, ringMat = null, glanz = null, eingepasst = null, punkte = null;
    var winkel = START_WINKEL, tempo = 0, letzteBeruehrung = 0, pausiert = false, laedt = false, zustand = null;
    var groesse = { b: 1, h: 0.7, l: LAENGE };

    function verlaufTextur(innen, aussen, kante) {
        var c = document.createElement('canvas');
        c.width = c.height = 128;
        var g = c.getContext('2d');
        var r = g.createRadialGradient(64, 64, 0, 64, 64, 64);
        r.addColorStop(0, innen);
        r.addColorStop(kante || 1, aussen);
        r.addColorStop(1, aussen);
        g.fillStyle = r;
        g.fillRect(0, 0, 128, 128);
        var tex = new T.CanvasTexture(c);
        return tex;
    }

    function hexMitAlpha(hex, a) {
        var n = parseInt(hex.slice(1), 16);
        return 'rgba(' + ((n >> 16) & 255) + ',' + ((n >> 8) & 255) + ',' + (n & 255) + ',' + a + ')';
    }

    /** Einmal je Seite: Drehteller, Scheibe, Lichtring, Bodenlicht, Oberlicht. */
    function aufbauen() {
        if (teller) return;
        T = root.THREE;
        var szene = karte.scene;
        teller = new T.Group();
        teller.rotation.y = winkel;
        szene.add(teller);

        var scheibe = new T.Mesh(new T.CylinderGeometry(RADIUS, RADIUS * 1.02, 0.05, 72),
            new T.MeshStandardMaterial({ color: 0x0c0f13, metalness: 0.55, roughness: 0.42 }));
        scheibe.position.y = -0.026;
        szene.add(scheibe);

        // Spot auf der Scheibe (hell in der Mitte, zum Rand weg)
        glanz = new T.Mesh(new T.CircleGeometry(RADIUS * 0.98, 64),
            new T.MeshBasicMaterial({ map: verlaufTextur('rgba(255,255,255,0.22)', 'rgba(255,255,255,0)'),
                transparent: true, depthWrite: false, blending: T.AdditiveBlending }));
        glanz.rotation.x = -Math.PI / 2;
        glanz.position.y = 0.001;
        szene.add(glanz);

        ringMat = new T.MeshBasicMaterial({ color: new T.Color(akzent) });
        ring = new T.Mesh(new T.TorusGeometry(RADIUS + 0.015, 0.016, 8, 128), ringMat);
        ring.rotation.x = Math.PI / 2;
        ring.position.y = 0.0;
        szene.add(ring);

        // Bodenlicht um die Scheibe herum (unter der Scheibe, nur der Rand ist sichtbar)
        var boden = new T.Mesh(new T.PlaneGeometry(RADIUS * 3.4, RADIUS * 3.4),
            new T.MeshBasicMaterial({ map: verlaufTextur(hexMitAlpha(akzent, 0.55), hexMitAlpha(akzent, 0), 0.95),
                transparent: true, depthWrite: false, blending: T.AdditiveBlending }));
        boden.rotation.x = -Math.PI / 2;
        boden.position.y = -0.052;
        boden.name = 'bodenlicht';
        szene.add(boden);

        var oben = new T.SpotLight(0xffffff, 0.9, 0, Math.PI / 5, 0.6, 1);
        oben.position.set(0, 6, 1.5);
        oben.target.position.set(0, 0, 0);
        szene.add(oben);
        szene.add(oben.target);
        var kante = new T.DirectionalLight(new T.Color(akzent), 0.35);
        kante.position.set(-4, 2.5, -4);
        szene.add(kante);
    }

    /** Statt der Einpassung von ev-card-3d: Auto auf Bühnenlänge, Räder auf die Scheibe, Mitte auf die Drehachse. */
    function einpassen() {
        var auto = karte.carModel;
        if (!auto || !karte.camera) return;
        aufbauen();
        if (eingepasst !== auto) {
            if (auto.parent) auto.parent.remove(auto);
            auto.rotation.set(0, 0, 0);
            auto.scale.set(1, 1, 1);
            auto.position.set(0, 0, 0);
            auto.updateMatrixWorld(true);
            var box = new T.Box3().setFromObject(auto);
            var g = box.getSize(new T.Vector3());
            var m = box.getCenter(new T.Vector3());
            var s = LAENGE / Math.max(g.x, g.z, 1e-6);
            auto.scale.set(s, s, s);
            auto.position.set(-m.x * s, -box.min.y * s, -m.z * s);
            groesse = { b: (g.x <= g.z ? g.x : g.z) * s, h: g.y * s, l: LAENGE };
            eingepasst = auto;
            if (zustand) punkteSetzen(zustand);
        }
        // ev-card-3d hängt das Modell nach der Einpassung an die Szene; hier immer zurück auf den Drehteller
        if (auto.parent !== teller) teller.add(auto);
        kamera();
    }

    function kamera() {
        var cam = karte.camera;
        var w = canvas.clientWidth || 300, h = canvas.clientHeight || 150;
        cam.aspect = w / h;
        var tan = Math.tan(cam.fov * Math.PI / 360);
        // Senkrecht: Auto + Scheibe passen; waagrecht: Scheibe mit Rand
        var d = Math.max(1.3 / tan, (RADIUS * 1.3) / (tan * cam.aspect));
        cam.position.set(0, d * 0.30, d);
        cam.lookAt(0, groesse.h * 0.22, 0);
        cam.updateProjectionMatrix();
    }

    karte._autoFit = einpassen;   // nur diese Instanz; der gemeinsame Renderer bleibt unverändert

    // ---------- Live-Zustand als Leuchtpunkte ----------

    function punktTextur() {
        return verlaufTextur('rgba(255,255,255,1)', 'rgba(255,255,255,0)', 0.9);
    }

    function lage(name) {
        var b = groesse.b / 2, h = groesse.h, l = groesse.l / 2;
        // Modell schaut nach -Z, +X ist die rechte Fahrzeugseite
        switch (name) {
            case 'lf': return [-b, h * 0.45, -l * 0.12];
            case 'rf': return [b, h * 0.45, -l * 0.12];
            case 'lr': return [-b, h * 0.45, l * 0.28];
            case 'rr': return [b, h * 0.45, l * 0.28];
            case 'trunk': return [0, h * 0.62, l];
            case 'hood': return [0, h * 0.55, -l * 0.8];
            case 'vl': return [-b * 0.9, h * 0.78, -l * 0.08];
            case 'vr': return [b * 0.9, h * 0.78, -l * 0.08];
            case 'hl': return [-b * 0.9, h * 0.78, l * 0.3];
            case 'hr': return [b * 0.9, h * 0.78, l * 0.3];
            case 'dach': return [0, h * 1.0, 0];
        }
        return null;
    }

    function punkteSetzen(z) {
        if (!teller || !T) return;
        if (punkte) { teller.remove(punkte); punkte.traverse(function (n) { if (n.material) n.material.dispose(); }); }
        punkte = new T.Group();
        var tex = punktTextur();
        function setze(name) {
            var p = lage(name);
            if (!p) return;
            var sp = new T.Sprite(new T.SpriteMaterial({ map: tex, color: new T.Color(OFFEN_FARBE),
                transparent: true, depthWrite: false }));
            sp.position.set(p[0], p[1], p[2]);
            sp.scale.set(0.3, 0.3, 0.3);
            punkte.add(sp);
        }
        var k;
        if (z.tueren) for (k in z.tueren) if (z.tueren[k] === true) setze(k);
        if (z.fenster) for (k in z.fenster) if (z.fenster[k] === true) setze(k);
        teller.add(punkte);
    }

    function ringFarbe(t) {
        if (!ringMat) return;
        if (laedt) {
            var a = 0.55 + 0.45 * Math.sin(t / 600);
            ringMat.color.set(LADE_GRUEN).multiplyScalar(a);
        } else {
            ringMat.color.set(akzent);
        }
    }

    // ---------- Bewegung, Bildrate, Pause ----------

    var geplant = false, letzte = 0;

    function braucht() {
        if (pausiert || document.hidden) return false;
        var leer = drehen && (Date.now() - letzteBeruehrung > LEERLAUF_NACH_MS);
        return leer || Math.abs(tempo) > 0.0005 || laedt || ziehen;
    }

    function planen() {
        if (geplant || !braucht()) return;
        geplant = true;
        setTimeout(function () {
            requestAnimationFrame(schritt);
        }, Math.max(0, 1000 / fps - (Date.now() - letzte)));
    }

    function schritt() {
        geplant = false;
        var jetzt = Date.now();
        var dt = Math.min(0.2, letzte ? (jetzt - letzte) / 1000 : 1 / fps);
        letzte = jetzt;
        if (!ziehen) {
            if (Math.abs(tempo) > 0.0005) { winkel += tempo; tempo *= Math.pow(0.9, dt * 60); }
            else if (drehen && jetzt - letzteBeruehrung > LEERLAUF_NACH_MS) winkel += LEERLAUF * dt;
        }
        zeichnen(jetzt);
        planen();
    }

    function zeichnen(t) {
        if (!teller) return;
        teller.rotation.y = winkel;
        ringFarbe(t || Date.now());
        karte._renderOnce();
    }

    // Wischen (Pointer Events, sonst Touch)
    var ziehen = false, x0 = 0, xLetzt = 0;
    function runter(x) { ziehen = true; x0 = xLetzt = x; tempo = 0; letzteBeruehrung = Date.now(); planen(); }
    function weiter(x) {
        if (!ziehen) return;
        var dx = x - xLetzt;
        xLetzt = x;
        var w = canvas.clientWidth || 600;
        var d = dx / w * Math.PI * 1.6;
        winkel += d;
        tempo = d;
        letzteBeruehrung = Date.now();
        zeichnen();
    }
    function hoch() { if (!ziehen) return; ziehen = false; letzteBeruehrung = Date.now(); planen(); }

    if (root.PointerEvent) {
        canvas.addEventListener('pointerdown', function (e) { try { canvas.setPointerCapture(e.pointerId); } catch (x) {} runter(e.clientX); });
        canvas.addEventListener('pointermove', function (e) { weiter(e.clientX); });
        canvas.addEventListener('pointerup', hoch);
        canvas.addEventListener('pointercancel', hoch);
    } else {
        canvas.addEventListener('touchstart', function (e) { if (e.touches[0]) runter(e.touches[0].clientX); }, { passive: true });
        canvas.addEventListener('touchmove', function (e) { if (e.touches[0]) weiter(e.touches[0].clientX); }, { passive: true });
        canvas.addEventListener('touchend', hoch);
        canvas.addEventListener('touchcancel', hoch);
    }

    document.addEventListener('visibilitychange', function () { if (!document.hidden) planen(); });
    canvas.addEventListener('webglcontextlost', function () { melde('fehler'); pausiert = true; }, false);

    api.pause = function (an) { pausiert = !!an; if (!pausiert) { letzte = 0; planen(); } };
    api.zustand = function (z) {
        if (!z || typeof z !== 'object') return;
        zustand = z;
        laedt = z.laedt === true;
        punkteSetzen(z);
        zeichnen();
        planen();
    };
    api.drehen = function (an) { drehen = !!an; planen(); };

    // ---------- Start ----------

    karte.onceAfterRender(function () {
        var gut = true;
        try {
            var p = (karte.renderer && karte.renderer.info && karte.renderer.info.programs) || [];
            for (var i = 0; i < p.length; i++) if (p[i].diagnostics && p[i].diagnostics.runnable === false) gut = false;
        } catch (e) { gut = false; }
        if (!gut) { melde('fehler'); return; }
        einpassen();
        zeichnen();
        melde('bereit');
        letzteBeruehrung = Date.now() - LEERLAUF_NACH_MS + 1500;   // kurz stehen lassen, dann langsam drehen
        planen();
    });
    setTimeout(function () { if (!fertig) melde('fehler'); }, 20000);
    karte.setColor(farbe);
    karte.setModel(modell);
    root.addEventListener('pagehide', function () { pausiert = true; try { karte.dispose(); } catch (e) {} });
}(window));
