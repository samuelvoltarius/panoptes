# 3D-Automodelle und Fahrzeugbilder – Herkunft

Seit 0.1.43.60 zeigt Panoptes nur noch eigene Automodelle. Sie werden auch vom Launcher, der Handy-App, der Web-App und dem
EV-Cockpit verwendet und unter https://byd.serveone.at/tiles/models/ ausgeliefert.

## Eigene Modelle (Panoptes)

Alle 31 Fahrzeuge sind in Blender selbst gebaut. Es steckt keine fremde Geometrie, keine fremde Textur und kein Foto darin.
Logos und Schriftzüge zeigen die Modelle in der App nicht. Die Formen sind an frei lizenzierten Fotos von Wikimedia Commons
vermessen; die Fotos und ihre Urheber stehen in `FOTONACHWEISE.md`. Anzeige unter dem Auto: „3D: eigenes Modell“.

- BYD Seal
- BYD Sealion 7
- BYD Shark
- BYD Seal U
- BYD Seal U DM-i
- BYD Dolphin
- BYD Atto 3
- BYD Atto 3 Evo
- BYD Atto 2
- BYD Han
- BYD Tang
- BYD M6
- BYD Dolphin Surf
- BYD Seal 6 GT
- BYD Seal 6 DM-i Touring
- BYD Destroyer 05
- BYD Atto 2 DM-i
- BYD Seal 6 DM-i
- BYD Dolphin G DM-i
- BYD Sealion 5 DM-i
- BYD Atto 8 EV
- BYD Atto 8 DM-p
- BYD Song Pro DM-i
- BYD M9
- BYD Ti7
- Denza Z9GT EV
- Denza Z9GT DM
- Denza D9 DM-i
- Denza B5
- Denza B8
- Denza Bao 3

Baugleiche Karosserien teilen sich ein Modell (Denza Z9GT EV/DM, Atto 8 EV/DM-p, Song Pro DM-i/Sealion 5 DM-i).
Herstellernamen und Fahrzeugbezeichnungen dienen nur der Zuordnung und gehören ihren Inhabern. Panoptes steht in keiner
Verbindung zu den Herstellern.

## Fahrzeugbilder

Die Bilder im Launcher (`assets/fahrzeug/`), auf der Fahrzeugseite von Panoptes (`web/shared/models/bilder/`) und die neutrale
Silhouette (`vehicle_fallback.webp`) sind mit Blender aus denselben eigenen Modellen gerendert
(`tools/launcher_fahrzeugbilder.py`). Die Szenen-Hintergründe im Launcher sind ebenfalls selbst gebaut
(`tools/render_launcher_szenen.py`). Es sind keine KI-Bilder.

## Frühere Versionen

Bis 0.1.43.59 enthielt Panoptes Modelle von Nazh Design (Sketchfab, CC BY 4.0) und freigestellte Fotos von Wikimedia Commons.
Beides ist nicht mehr enthalten. Die Nachweise dazu stehen in den Lizenzdateien der jeweiligen Version.
