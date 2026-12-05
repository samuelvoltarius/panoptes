/* Panoptes Tacho-Designer: Hintergrund-Sammlung. Alle Bilder selbst mit Code gezeichnet (designer_test/hintergruende_bauen.py),
   keine Fotos, keine KI-Bilder, keine Logos. Je Bild ein Vorschlag fuer Schleier- (= Hintergrund-) und Ziffernfarbe.
   Erzeugt, nicht von Hand aendern. Laeuft im Browser (window.PanoptesTachoHintergruende) und in Node (module.exports). */
(function (wurzel) {
    'use strict';
    var LISTE = [
 {
  "id": "carbon",
  "de": "Carbon",
  "en": "Carbon",
  "datei": "hintergruende/carbon.jpg",
  "schleier": "#07090C",
  "ziffern": "#FFFFFF",
  "zeichen": 22915,
  "sha256": "d4e8ea8a8c8225b443611f112153f4e8ee33714bc3a3e4fca0fc7952aedd3b06"
 },
 {
  "id": "metall",
  "de": "Gebürstetes Metall",
  "en": "Brushed metal",
  "datei": "hintergruende/metall.jpg",
  "schleier": "#11151A",
  "ziffern": "#FFFFFF",
  "zeichen": 20267,
  "sha256": "8447866f394fedcb037ee23623849df50bb66a7cc568d65fa452cf16b0e22dc9"
 },
 {
  "id": "leder",
  "de": "Leder",
  "en": "Leather",
  "datei": "hintergruende/leder.jpg",
  "schleier": "#140B06",
  "ziffern": "#FFF4E8",
  "zeichen": 22579,
  "sha256": "c906c017d1e42ae43edb6df43fc552e135a853f60be5c77ea7f5c0db07db9dca"
 },
 {
  "id": "riffelblech",
  "de": "Riffelblech",
  "en": "Tread plate",
  "datei": "hintergruende/riffelblech.jpg",
  "schleier": "#0E1115",
  "ziffern": "#FFFFFF",
  "zeichen": 22523,
  "sha256": "bd882cff2dc16abad3303ad46c9cc1b8fdf0be7b89a46828ed55092db587e10f"
 },
 {
  "id": "granit",
  "de": "Granit",
  "en": "Granite",
  "datei": "hintergruende/granit.jpg",
  "schleier": "#0C0D0F",
  "ziffern": "#FFFFFF",
  "zeichen": 21487,
  "sha256": "d7a9d24eb58bb529b2ca4a2780653c94d5d2e1db8d3c0a6060c1951feb82f780"
 },
 {
  "id": "holz",
  "de": "Holz",
  "en": "Wood",
  "datei": "hintergruende/holz.jpg",
  "schleier": "#160B04",
  "ziffern": "#FFF1E0",
  "zeichen": 22883,
  "sha256": "dc5dba417686ab8ea59c6b4b006ba095a6bcdb156d595f38b36ba6ffbca6f8c4"
 },
 {
  "id": "hoehenlinien",
  "de": "Höhenlinien",
  "en": "Contour lines",
  "datei": "hintergruende/hoehenlinien.jpg",
  "schleier": "#03140F",
  "ziffern": "#EFFFF8",
  "zeichen": 21827,
  "sha256": "e5999fc94a0dd30e4ca97de13742aa953409144c38731f7d2a69e6d321181983"
 },
 {
  "id": "berge",
  "de": "Bergsilhouette",
  "en": "Mountain silhouette",
  "datei": "hintergruende/berge.jpg",
  "schleier": "#0F0A18",
  "ziffern": "#FFFFFF",
  "zeichen": 10079,
  "sha256": "72ea6d13f5fbbe42a23a94f23ae8d165cabc8f58483087e276863121dfbf2d30"
 },
 {
  "id": "sterne",
  "de": "Sternenhimmel",
  "en": "Starry sky",
  "datei": "hintergruende/sterne.jpg",
  "schleier": "#02040C",
  "ziffern": "#FFFFFF",
  "zeichen": 23375,
  "sha256": "4a5b731f10bbd3d1f01af77bd186e3de764b19c5213f8e82d628feb356bf24de"
 },
 {
  "id": "nachtstrasse",
  "de": "Nachtstraße",
  "en": "Night road",
  "datei": "hintergruende/nachtstrasse.jpg",
  "schleier": "#05050A",
  "ziffern": "#FFFFFF",
  "zeichen": 10255,
  "sha256": "f5fe42bd472d42f07f7f330dfd53b7c1fd46f28b756f4f63e80c3303f73cf7c1"
 },
 {
  "id": "aurora",
  "de": "Polarlicht",
  "en": "Aurora",
  "datei": "hintergruende/aurora.jpg",
  "schleier": "#010A10",
  "ziffern": "#F0FFF8",
  "zeichen": 16631,
  "sha256": "8e7db2eb71d37774cb9d075cb0ba2e5cd5b1fa1bdcad162552f7e2004b649585"
 },
 {
  "id": "nebel",
  "de": "Nebel",
  "en": "Nebula",
  "datei": "hintergruende/nebel.jpg",
  "schleier": "#05061A",
  "ziffern": "#FFFFFF",
  "zeichen": 6451,
  "sha256": "06b1b4036a4e467d7b3040273e85ba78da75dc60f0d78a31fe757438d9782124"
 },
 {
  "id": "hexagon",
  "de": "Hexagon",
  "en": "Hexagon",
  "datei": "hintergruende/hexagon.jpg",
  "schleier": "#060B12",
  "ziffern": "#FFFFFF",
  "zeichen": 23195,
  "sha256": "69195443f2ee269f75e282c41ec6d3f4552f2429c1fb0155d3135e38d4c8b8b8"
 },
 {
  "id": "rennstreifen",
  "de": "Rennstreifen",
  "en": "Racing stripes",
  "datei": "hintergruende/rennstreifen.jpg",
  "schleier": "#0B0C0E",
  "ziffern": "#FFFFFF",
  "zeichen": 12675,
  "sha256": "e00a3fe5493c40e004eccfe99ffd7e9ae7350548235322db554e47a973f494f0"
 },
 {
  "id": "retro",
  "de": "Retro-Raster",
  "en": "Retro grid",
  "datei": "hintergruende/retro.jpg",
  "schleier": "#0C0016",
  "ziffern": "#FFFFFF",
  "zeichen": 22503,
  "sha256": "6a98ddc570048b997944af1e256b4cebaf4f3f1710657ea3afe720feb1ad3e12"
 },
 {
  "id": "punktraster",
  "de": "Punktraster",
  "en": "Dot matrix",
  "datei": "hintergruende/punktraster.jpg",
  "schleier": "#06080D",
  "ziffern": "#FFFFFF",
  "zeichen": 22487,
  "sha256": "1dc9a32907007cbf505f44dbb91cda926307a8b2b90274d6b2b3bc0e7d6e1780"
 },
 {
  "id": "wellen",
  "de": "Wellenlinien",
  "en": "Wave lines",
  "datei": "hintergruende/wellen.jpg",
  "schleier": "#050812",
  "ziffern": "#FFFFFF",
  "zeichen": 23443,
  "sha256": "ddbaa1c64516698fe8c7ec5a7011afbd49f5f1913cb513915ba3a5afebae557d"
 },
 {
  "id": "platine",
  "de": "Platine",
  "en": "Circuit board",
  "datei": "hintergruende/platine.jpg",
  "schleier": "#020D07",
  "ziffern": "#F0FFF4",
  "zeichen": 23199,
  "sha256": "78ede6c870b37a77cdf54fb3211a733462c47599347e437adcc4ef920e9edc64"
 },
 {
  "id": "facetten",
  "de": "Facetten",
  "en": "Facets",
  "datei": "hintergruende/facetten.jpg",
  "schleier": "#06101F",
  "ziffern": "#FFFFFF",
  "zeichen": 14071,
  "sha256": "834ee3ff9a0f3952f47a88923ccd55c7ac646c91ecad4212564e10ef0da94852"
 },
 {
  "id": "dunkelblau",
  "de": "Ruhiges Dunkelblau",
  "en": "Calm dark blue",
  "datei": "hintergruende/dunkelblau.jpg",
  "schleier": "#040A18",
  "ziffern": "#FFFFFF",
  "zeichen": 4983,
  "sha256": "6e50278c57d9f34d60b43b13a7f1d14ec31bda50ec69597519bffb6ff349b8f2"
 }
];
    /** Bild als data-URL holen (bleibt im Browser; die Datei liegt neben dieser Seite). basis = Ordner von tacho-hintergruende.js. */
    function laden(id, basis, fertig) {
        var h = null;
        for (var i = 0; i < LISTE.length; i++) if (LISTE[i].id === id) h = LISTE[i];
        if (!h) { fertig(null); return; }
        var x = new XMLHttpRequest();
        x.open('GET', (basis || '') + h.datei);
        x.responseType = 'blob';
        x.onload = function () {
            if (x.status && x.status !== 200 || !x.response) { fertig(null); return; }
            var r = new FileReader();
            r.onload = function () { fertig(String(r.result).replace(/^data:[^;]*;/, 'data:image/jpeg;'), h); };
            r.onerror = function () { fertig(null); };
            r.readAsDataURL(x.response);
        };
        x.onerror = function () { fertig(null); };
        x.send();
    }
    var M = { LISTE: LISTE, laden: laden };
    if (typeof module === 'object' && module.exports) module.exports = M;
    else wurzel.PanoptesTachoHintergruende = M;
})(this);
