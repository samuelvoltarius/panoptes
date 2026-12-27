# Third-Party Notices – Panoptes

Panoptes' own source code is licensed under the MIT License (see [LICENSE](LICENSE)). This includes the DiLink 5 camera library `libdilink5_camera.so`: since version 0.1.9 its connection to `fast_cam_capture` is Panoptes' own clean-room code (see "DiLink 5 camera library" below).

**The APK as a whole contains GPL-3.0 and AGPL-3.0 parts**: the separate program `fast_cam_capture` (GPL-3.0) and the detection model YOLO26n (AGPL-3.0; the unused fallback YOLO11n was removed in December 2026, replacing both parts with Apache-2.0/MIT components is planned, see docs/ENTSCHEIDUNG_GPL_AGPL_C2.md). The complete source code of Panoptes is published in this repository; the license texts are in [LICENSES/](LICENSES/) and inside the app (`assets/licenses/`).

Panoptes is based on **OverDrive** by Yash Srivastava, published under the MIT License. Its copyright
and permission notice is retained in [LICENSE](LICENSE) and in the app (`app/src/main/assets/licenses/LICENSES.txt`).

Since 0.1.43.22 Panoptes also carries later fixes from the OverDrive repository (https://github.com/yash-srivastava/Overdrive-release), contributed there under the same MIT License: pull requests #594, #595, #598, #627, #648, #649, #650, #651, #652, #653, #654, #656, #657, #689, #708, #771, #776, #788, #818 and #823 (the last two in the final form of the upstream main branch), and #674 together with the maintainer's revision of it in commit `d50b89966`. Since 0.1.43.51 the ideas of #2007, #2548 and #2673 are used in own code (`ai/KiThreads`, `geo/GpsZeit`, `parking/`). They were adapted to Panoptes' package names; the OverDrive copyright and permission notice above covers them.

Since 0.1.43.23 it also carries OverDrive pull requests #1404, #1466, #1492, #1496, #1501, #1511, #1527, #1704, #1708, #1710, #1715, #1724, #1726 and #1759 (from the final form of the upstream main branch; #1404, #1501 and #1710 ported by hand, #1501 together with the arm-reload part of #1401), and pull requests #1401, #1473, #1506 and #1521 (#1401 and #1521 ported by hand), under the same MIT License and the OverDrive notice above.

Since 0.1.43.51 interrupted recordings are repaired from a small journal written next to the recording. The idea comes from OverDrive pull requests #1826 and #1997 (MIT); the code is Panoptes' own. The pattern that tells removable cards apart for Android's media index follows pull request #2501 (MIT).

The OEM navigation-payload layout, BYD cluster icon mapping and AutoContainer message contract are
derived from **BYD DashCast** by Cedric Carre (https://github.com/Kiroha/byd-dashcast,
reviewed commit `174fcf89a2ec22a5cdfa11b844d240e001b1f6c3`), MIT License. The inactive multi-app
driver-display layout model and transaction design were informed by the same project.
Panoptes reimplements the transport and lifecycle around its own navigation engine and does not
bundle DashCast's daemons or UI. DashCast's full MIT notice is retained in
[`LICENSES/DashCast-MIT.txt`](LICENSES/DashCast-MIT.txt) and in the app
(`app/src/main/assets/licenses/LICENSES.txt`).

The MIT License applies **only** to the code of Panoptes and OverDrive. The app bundles the third-party
components listed below. Each of them stays under its own license, and those licenses, not MIT,
govern these components.

## DiLink 5 camera library (MIT since 0.1.9)

`libdilink5_camera.so` (JNI library of the DiLink 5 camera path) is Panoptes' own code under the MIT License.
Its client for the socket protocol of `fast_cam_capture` (`app/src/main/cpp/camera/pkam_client.{h,cpp}`,
`app/src/main/cpp/include/pkam_protokoll.h`) was written in version 0.1.9 as a clean-room implementation: from a
plain interface description only, by a developer who had not seen the earlier code. Up to version 0.1.8 this library
contained three files derived from [FAST_CAM_CAPTURE](https://github.com/francescodoffizi/FAST_CAM_CAPTURE)
(GPL-3.0-or-later); they are no longer part of the source or the build.
`app/src/main/cpp/camera/fast_cam_release_guard.c` is Panoptes/OverDrive's own code (MIT) and is built as a
**separate** library (`libfast_cam_release_guard.so`).

## Bundled native binaries (`app/src/main/jniLibs/`)

| Component | Upstream | Version | License | Modified? |
|-----------|----------|---------|---------|-----------|
| tailscale | https://github.com/tailscale/tailscale | v1.96.4 | BSD-3-Clause | **Yes**, see "Modifications" |
| wgproxy (`libwireguard.so`) | [`tools/wireguard`](tools/wireguard), built on [wireguard-go](https://git.zx2c4.com/wireguard-go) | pinned in `tools/wireguard/go.mod` | MIT; bundles gVisor netstack (Apache-2.0) and golang.org/x/{crypto,net,sys,time} (BSD-3-Clause) | No |
| fast_cam (`assets/dilink5/fast_cam_capture`, byte-identical copy `jniLibs/arm64-v8a/libfast_cam_capture.so`) | [francescodoffizi/FAST_CAM_CAPTURE](https://github.com/francescodoffizi/FAST_CAM_CAPTURE) | release v1.0.0 (tag `v1.0.0`, commit c15d7b6, 2026-09-13); the bundled binaries were taken over from OverDrive, the exact build commit is not recorded | **GPL-3.0-or-later** | No |

## Machine-learning models (`app/src/main/assets/models/`)

| Component | Upstream | License |
|-----------|----------|---------|
| YOLO26n (`yolo26n.tflite`) | https://github.com/ultralytics/ultralytics | **AGPL-3.0** |
| Signage text detection/recognition (`signage_det.tflite`, `signage_rec.tflite`, `signage_charset.txt`) | [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) en_PP-OCRv3 mobile det/rec, converted to TFLite (fp16) by OverDrive | Apache-2.0 (modified: format conversion) |

## Native libraries linked into the app

| Component | Upstream | License |
|-----------|----------|---------|
| OpenCV 4.10.0 (static build from [opencv-mobile](https://github.com/nihui/opencv-mobile) v31, since 0.1.43.58) | https://github.com/opencv/opencv | Apache-2.0 |
| OpenH264 | https://github.com/cisco/openh264 | BSD-2-Clause |
| LiteRT (formerly TensorFlow Lite; `libtensorflowlite_jni.so`, from `com.google.ai.edge.litert:litert`, since 0.1.43.23) | https://github.com/google-ai-edge/LiteRT | Apache-2.0 |
| Vosk (`libvosk.so`, from `com.alphacephei:vosk-android`) | https://github.com/alphacep/vosk-api | Apache-2.0; bundles Kaldi (Apache-2.0), OpenFst (Apache-2.0), OpenBLAS (BSD-3-Clause) |
| JNA (`libjnidispatch.so`, from `net.java.dev.jna:jna`) | https://github.com/java-native-access/jna | dual-licensed LGPL-2.1-or-later / Apache-2.0 – **used under Apache-2.0** |

## Java/Kotlin libraries (Gradle dependencies)

Including AndroidX and Material Components (Apache-2.0), FlatBuffers Java (Apache-2.0), MapLibre Native Android (BSD-2-Clause),
dadb (Apache-2.0), OkHttp (Apache-2.0), ZXing (Apache-2.0, auch im Launcher für den Datei-QR), LiteRT Java and LiteRT Support, formerly TensorFlow Lite (Apache-2.0),
Eclipse Paho MQTT (EPL-2.0 / EDL-1.0), H2 Database (MPL-2.0 / EPL-1.0), Java-WebSocket (MIT), Vosk (Apache-2.0)
and JNA (used under Apache-2.0).
The exact list and versions are in `app/build.gradle.kts` and `gradle/libs.versions.toml`.

### Vosk speech recognition (details, wake-word measurement)

| Component | Upstream | Version | License | Modified? |
|-----------|----------|---------|---------|-----------|
| Vosk Android (`com.alphacephei:vosk-android`, Maven Central) | https://github.com/alphacep/vosk-api | 0.3.47 | Apache-2.0 | No |
| JNA (`net.java.dev.jna:jna`, Maven Central) | https://github.com/java-native-access/jna | 5.13.0 | LGPL-2.1-or-later / Apache-2.0 – **used under Apache-2.0** | No |

Used only by the switched-off wake-word measurement (setting `sprache.weckwortMessung`, default off). Only the arm64-v8a
native libraries are packaged. **No speech model is bundled in the APK.** For a measurement, the model
`vosk-model-small-de-0.15` (Apache-2.0, https://alphacephei.com/vosk/models) is placed on the device separately.
Audio never leaves the device and is not stored; only numbers are kept.

Since 0.1.43 the same library also serves the offline voice commands (setting `sprache.befehle`, default off; see
`docs/SPRACHBEFEHLE.md`). Models are placed on the device separately, never downloaded automatically:
`vosk-model-small-de-0.15` and `vosk-model-small-en-us-0.15` (Apache-2.0 per the model list at
https://alphacephei.com/vosk/models; check the `COPYING` file shipped inside each model when placing it).

Since 0.1.43.2 (P2b) the app can also download these two models **on tap only** (Settings → All settings → Data sharing),
from the fixed official source and only with the fixed SHA-256 below; a mismatching file is discarded.

| Model | Source | Size (zip) | SHA-256 (zip) | License |
|---|---|---|---|---|
| `vosk-model-small-de-0.15` | https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip | 46 499 967 B | `b7e53c90b1f0a38456f4cd62b366ecd58803cd97cd42b06438e2c131713d5e43` | Apache-2.0 (`COPYING` in the archive, checked 13.11.2026) |
| `vosk-model-small-en-us-0.15` | https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip | 41 205 931 B | `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498` | Apache-2.0 **as stated by the rights holder on the official model list** (checked 13.11.2026). The archive itself contains **no** `COPYING`/license file, only a README with “Copyright 2020 Alpha Cephei Inc”. |

## Web libraries (`app/src/main/assets/web/shared/vendor/`, fonts in `.../fonts/`)

| Component | Upstream | Version | License |
|-----------|----------|---------|---------|
| MapLibre GL JS | https://github.com/maplibre/maplibre-gl-js | 4.7.1 | BSD-3-Clause (`vendor/maplibre-gl-LICENSE.txt`) |
| PMTiles (JavaScript) | https://github.com/protomaps/PMTiles | 3.2.1 | BSD-3-Clause (`vendor/pmtiles-LICENSE.txt`) |
| three.js, GLTFLoader, DRACOLoader, OrbitControls | https://github.com/mrdoob/three.js | see file headers | MIT |
| Draco decoder | https://github.com/google/draco | see file headers | Apache-2.0 |
| JMuxer | https://github.com/samirkumardas/jmuxer | 2.0.4 | MIT (`vendor/jmuxer-LICENSE.txt`) |
| GSAP | https://gsap.com | 3.12.5 | GSAP Standard "No Charge" License, https://gsap.com/standard-license (license header kept unchanged in `vendor/gsap.min.js`; Panoptes is free and not a visual animation builder) |
| QR Code Generator (Kazuhiko Arase) | https://github.com/kazuhikoarase/qrcode-generator | 1.4.4 | MIT |
| Manrope, Sora (fonts) | Google Fonts | – | SIL Open Font License 1.1 (`fonts/*-OFL.txt`) |

## Map data, 3D models and other data

- **Map data** © OpenStreetMap contributors, [ODbL 1.0](https://opendatacommons.org/licenses/odbl/). Protomaps basemap, terrain © Mapterhorn. The attribution is shown on every map.
- **Aerial images** (optional, off by default, since 0.1.43.53): orthophoto by [basemap.at](https://basemap.at), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), loaded directly from the provider, Austria only; tiles at the border are cropped (changed). “Datenquelle: basemap.at” is shown on the map while it is on. The outline of Austria (`web/shared/oesterreich-grenze.json`) is derived from OpenStreetMap relation 16239 (© OpenStreetMap contributors, ODbL 1.0, simplified).
- **Speed cameras** from OpenStreetMap (ODbL), served via the project's own server.
- **Speed limits** (Panoptes Launcher, optional) from OpenStreetMap `maxspeed` (© OpenStreetMap contributors, ODbL 1.0), along the Panoptes route, served via the project's own route planner (Valhalla). Only where OpenStreetMap has a value; no guessing.
- **3D vehicle models:** models by [Nazh Design](https://sketchfab.com/NazhDesign) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) (logos removed, mesh reduced, Draco-compressed), plus models built for Panoptes under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). Full list: `app/src/main/assets/licenses/MODELLE_LIZENZEN.md`.
- **Vehicle pictures** (`app/src/main/res/drawable-nodpi/vehicle_*.webp`, since 0.1.20): rendered for Panoptes with `tools/render_vehicle_art.py` (Blender) from the CC BY 4.0 models by [Nazh Design](https://sketchfab.com/NazhDesign): “2023 BYD Seagull”, “2024 BYD Seal Performance AWD”, “2023 BYD Song Plus” (Seal U), “2024 BYD Dolphin Premium Long Range”, “2024 BYD Atto 3 Superior Extended Range” – changed (rendered, cropped). `vehicle_fallback.webp` is a neutral silhouette derived from the “2023 BYD Song Plus” render. Earlier press photos without a licence were removed.
- **Launcher vehicle pictures** (`panoptes-launcher/src/main/assets/fahrzeug/*_grund.webp`, `*_lack.webp`, since 0.1.43.4; the same renders since 0.1.43.5 also in Panoptes, `app/src/main/assets/web/shared/models/bilder/`, served by `/api/models/art`): three-quarter views rendered for Panoptes (Blender, own camera, light and paint mask – changed) from the same CC BY 4.0 models by [Nazh Design](https://sketchfab.com/NazhDesign) (seagull/Dolphin Surf, seal, seal-u, dolphin, atto3; logos removed). The attribution “3D: Nazh Design · CC BY 4.0 · verändert” is shown under the picture. Details: `panoptes-launcher/src/main/assets/fahrzeug/QUELLEN.md`.
- **Launcher vehicle photos** (`panoptes-launcher/src/main/assets/fahrzeug/*_foto.webp`, since 0.1.43.4), all from Wikimedia Commons, changed for Panoptes (since 0.1.43.5 cut out from the background with a soft ground shadow on a transparent background; number plates, badges, signs and persons made unrecognisable or removed). Since 0.1.43.5 the same photos are also shown in Panoptes. Changed versions of CC BY-SA photos are released under the same licence. The credit is shown under each photo.
  - BYD Sealion 7 (`sealion7_foto.webp`, since 0.1.43.5): “BYD Sealion 7, RWD, Japan, 2025, front.jpg” by Kazyakuruma, [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), source https://commons.wikimedia.org/wiki/File:BYD_Sealion_7,_RWD,_Japan,_2025,_front.jpg
  - BYD Shark (`shark_foto.webp`): “BYD Shark 6 DMO Premium Aurora White.jpg” by Ethan Llamas, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), source https://commons.wikimedia.org/wiki/File:BYD_Shark_6_DMO_Premium_Aurora_White.jpg
  - BYD Seal U DM-i (`seal-u-dmi_foto.webp`): “BYD Seal U DM-i DSC 9308.jpg” by Alexander Migl, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), source https://commons.wikimedia.org/wiki/File:BYD_Seal_U_DM-i_DSC_9308.jpg
  - BYD Atto 2 (`atto2_foto.webp`): “BYD Atto 2 DSC 8763.jpg” by Alexander Migl, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), source https://commons.wikimedia.org/wiki/File:BYD_Atto_2_DSC_8763.jpg
  - BYD Tang (`tang_foto.webp`, since 0.1.43.6): “BYD Tang EV Snowy White 01.jpg” by Ethan Llamas, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), source https://commons.wikimedia.org/wiki/File:BYD_Tang_EV_Snowy_White_01.jpg
  - BYD M6 (`m6_foto.webp`): “BYD M6, Soekarno-Hatta International Airport, 2025 (01).jpg” by Bahnfrend, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), source https://commons.wikimedia.org/wiki/File:BYD_M6,_Soekarno-Hatta_International_Airport,_2025_(01).jpg
  - BYD Seal 6 GT (`seal6-gt_foto.webp`): “BYD Seal 06 GT 003.jpg” by Quzhouliulian, [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), source https://commons.wikimedia.org/wiki/File:BYD_Seal_06_GT_003.jpg
- **Charger data:** source and license of the live data are shown in the app below the map (for example EnBW, CC BY 4.0).

## Modifications (Apache-2.0 §4(b) notice of changes)

- Releases up to 0.1.7.x also bundled modified builds of **cloudflared** (based on 2025.7.0) and **zrok** (based on v1.1.x), both Apache-2.0. Changes: cloudflared got a proxy-aware edge dialer (`edgediscovery/dial.go`), zrok a SOCKS5 proxy and DNS override path (`cmd/zrok/main.go`). Both were removed in 0.1.8.
- **tailscale** (BSD-3-Clause, listed for transparency): (1) the local API uses loopback TCP instead of a unix socket, (2) the ACME client gets a resolver when the platform has none, (3) tailnet connections are forwarded to 127.0.0.1 only for the ports listed in `TS_NETSTACK_LOCAL_FORWARD_PORTS`, so loopback-only services on the head unit are not exposed. The patches are in `tools/patches/` and are applied by `tools/build-libtailscale.sh`.

## Source-derived work

- **OverDrive upstream changes ported in 0.1.43.22** (Yash Srivastava and contributors, MIT License, the same
  OverDrive notice as above; [yash-srivastava/Overdrive-release](https://github.com/yash-srivastava/Overdrive-release)):
  PR #516 (device ID never logged in clear; Panoptes logs a short SHA-256 prefix instead of the first/last characters),
  PR #475 (cellular relay part only: client and destination restrictions; the sing-box part does not apply),
  PR #686 (`network/RelayAdmissionGate.kt` taken over, proxy headers stripped before the origin, live tunnels closed
  on stop), the relay listener of upstream `main` (`d50b89966`: loopback plus the hotspot address via
  `bindHotspot`, never the wildcard), PR #412 (bounded initial request-body buffer), PR #1126 (auto-start switch
  read fresh and only when checkable, `STILL_ON`, automatic attempt only when parked with the screen on, last
  verified state per install; adapted to Panoptes' own post-update flow).
- **OverDrive upstream changes ported in 0.1.43.23** (Yash Srivastava and contributors, MIT License, the same
  OverDrive notice as above; [yash-srivastava/Overdrive-release](https://github.com/yash-srivastava/Overdrive-release)),
  each in the final form of the upstream main branch:
  PR #688 (`server/HttpRequestHead.java` taken over: bounded request line, header and body reading, strict
  Content-Length/Transfer-Encoding framing; Panoptes adds `utf8BodyReader` so the PR #412 body block stays),
  PR #1493 (JSON error instead of a dropped connection, without exception text; the surveillance part does not apply),
  PR #881 (serialized and time-limited MediaScanner indexing in `storage/StorageManager.java`, time-limited shell
  calls and staged location restart in `daemon/SentryDaemon.java`; the updater part was not taken over),
  PR #1729 (only the check that `validateJwt` accepts `typ` "JWT", written by hand; the Shortcut tokens were not
  taken over) and PR #1515 (OkHttp 4.12.1, Apache-2.0). The upstream unit tests for #688 and #881 were adapted to
  Panoptes' package names.
- **Bangcle / white-box AES port**: derived from reverse-engineering work by [Niek/BYD-re](https://github.com/Niek/BYD-re) and [jkaberg/pyBYD](https://github.com/jkaberg/pyBYD).
- **OverDrive changes ported after the fork** (MIT, Copyright (c) Yash Srivastava and OverDrive contributors, notice retained in [LICENSE](LICENSE)); each ported file names its source PR in a header comment:
  - PR #733 (merge `8310103`) and its follow-up in the v65.0 sync (`4aba33b`): isolated evaluation of each automation rule, the bounded execution history `automation/AutomationExecutionHistory.java`, and per-signal workers with health records in `automation/condition/ConditionalPoller.java`. Service Mode parts of that sync were not taken over.
  - PR #373 (merge `54fc937`): AC fan one level faster/slower (`stepAcFan` automation action, `ac_fan_step` key mapping, `step_fan` climate endpoint, `BydDataCollector.stepAcFanLevel`). Texts in de/en/fr/it/nl written for Panoptes.
  - PR #862 (merge `1e818d5`) in its final form from the v65.0 sync (`4aba33b`): driver seat occupancy re-arms after the driver door opens and positive evidence is lost (`automation/condition/DriverOccupancySession.java`, hooks in `BydEvent`, `DoorEvent`, `BydDataCollector`). Texts in de/en/fr/it/nl written for Panoptes.

## Wallbox adapters: specifications and data (Panoptes 0.1.11+)

No third-party code is bundled for the wallbox adapters; the Java implementations are our own. Protocol details and
device data were taken from the following projects as specifications, with attribution:

| Project | License | Used for |
|---------|---------|----------|
| [evcc](https://github.com/evcc-io/evcc) – Copyright (c) evcc.io (andig, naltatis, premultiply) | MIT | evcc REST API; go-e (`charger/go-e*`), Shelly (`meter/shelly/*`), KEBA UDP (`charger/keba-udp.go`, `keba/*`), Modbus register maps for KEBA P40 and Heidelberg Energy Control (`charger/keba-modbus.go`, `heidelberg-ec.go`, data in `web/shared/wallbox-modbus-modelle.json`), Easee (`charger/easee*`) and Zaptec (`charger/zaptec*`) cloud endpoints |
| [openWB](https://github.com/snaptec/openWB) 1.x and [openWB core](https://github.com/openWB/core) 2.x | GPL-3.0 | MQTT topic names and values only (interface facts, no code taken) for the openWB adapter |
| [openHAB add-ons](https://github.com/openhab/openhab-addons), Easee binding | EPL-2.0 | Easee API paths and field names only (interface facts, no code taken) |
| [tuya-local](https://github.com/make-all/tuya-local) – Copyright 2018 Nik Rolls, 2026 Jason Rumney and contributors | MIT | DP layout of Tuya EV chargers (`web/shared/wallbox-tuya-modelle.json`, entry `qccdz-standard`) |
| [Home Assistant core](https://github.com/home-assistant/core), Tuya integration | Apache-2.0 | Tuya category `qccdz` standard codes (`switch`, `charge_cur_set`, `work_state`, `power_total`) |
| [tinytuya](https://github.com/jasonacox/tinytuya) – Copyright (c) 2024 Jason Cox | MIT | Test oracle only (frame test vectors, simulator cross-check in `tools/wallbox/`); not shipped |
| [pymodbus](https://github.com/pymodbus-dev/pymodbus) 3.6.x | BSD-3-Clause | Test oracle only (Modbus TCP server in `tools/wallbox/modbus_orakel.py`); not shipped |

## Corresponding source (copyleft components)

**FAST_CAM_CAPTURE v1.0.0** is licensed under **GPL-3.0-or-later**; **YOLO26n** is licensed under **AGPL-3.0**.
`fast_cam_capture` runs as a separate program (own process) started by Panoptes; Panoptes' own code talks to it only through its command line and IPC socket.
The complete source code of Panoptes itself is published in this repository.
The corresponding source of FAST_CAM_CAPTURE is [tag v1.0.0](https://github.com/francescodoffizi/FAST_CAM_CAPTURE/tree/v1.0.0); the Ultralytics models come from https://github.com/ultralytics/ultralytics.

Releases up to 0.1.7.x also bundled **sing-box v1.12.14** (GPL-3.0-or-later; source: upstream tag [v1.12.14](https://github.com/SagerNet/sing-box/tree/v1.12.14)). It was removed in 0.1.8; the written offer below continues to cover those releases.

**Written offer:** For three years from the date of each release, we will provide, on request, the complete
corresponding source code of the GPL-3.0 and AGPL-3.0 components exactly as bundled in that release, at no
more than the cost of providing it. Contact: Alfred Aigner, **office (at) photo-aigner.at** (see [Impressum](https://byd.serveone.at/impressum)).

The full text of each license (GPL-3.0, AGPL-3.0, Apache-2.0, BSD-2-Clause, BSD-3-Clause, MPL-2.0, EPL-2.0,
OFL-1.1, CC BY 4.0, ODbL 1.0) is available from the respective upstream projects.
