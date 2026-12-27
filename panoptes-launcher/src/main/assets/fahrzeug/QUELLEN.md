# Fahrzeugbilder des Launchers – Quellen (0.1.43.60)

Alle Autobilder sind mit Blender aus eigenen 3D-Modellen von Panoptes gerendert. Welche Autos ein Bild haben, steht in
`app/src/main/assets/web/shared/models/manifest.json` (`"top": true`); die Vorlagen mit SHA-256 stehen in
`tools/launcher_eigene_modelle.json`. Erzeugt mit `python tools/launcher_fahrzeugbilder.py --glb ORDNER` (rendert mit
`tools/render_launcher_fahrzeug.py`, schneidet mit `tools/launcher_bilder_bauen.py` zu und schreibt `katalog.json`).
Keine KI-Bilder, keine Fotos, keine fremden Modelle, keine Schriftzüge oder Logos.

Sichtbar unter dem Bild: „3D: eigenes Modell“. Die Formen sind an frei lizenzierten Fotos von Wikimedia Commons vermessen; die
Fotos sind nicht enthalten. Urheber und Quellen: `FOTONACHWEISE.md` in Panoptes (assets/licenses). Markennamen gehören ihren Inhabern.

## Szenen (`assets/szenen/`)
Eigene Blender-Szenen aus Grundkörpern, Rauschen und Himmelsmodell (`tools/render_launcher_szenen.py`):
Studio, Stadt, Berge, Küste, Tiefgarage, Ladepark, je Tag und Nacht. Keine Fremdtexturen, keine KI.
