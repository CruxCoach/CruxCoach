# Third-Party Licenses

CruxCoach source code is licensed under the GNU General Public License v3.0
(see [LICENSE](LICENSE)). The CruxCoach **name and logo** are *not* covered
by GPLv3 — they are subject to a separate trademark policy
(see [TRADEMARK.md](TRADEMARK.md)) and the brand-asset license at
[`logos/LICENSE`](logos/LICENSE).

This document lists third-party components distributed with CruxCoach and the
licenses under which they are used.

Runtime dependencies pulled at build time (Gradle/Maven) are not listed here —
their license metadata is captured in the build output. This file documents
**vendored** sources and **bundled assets** that ship inside the repository
or APK.

---

## Vendored Source Code

### zstd (1.5.6) — Meta Platforms, Inc.

- **Location:** [`androidApp/src/main/cpp/zstd/`](androidApp/src/main/cpp/zstd/)
- **Upstream:** https://github.com/facebook/zstd
- **License:** Dual BSD-3-Clause OR GPLv2
- **CruxCoach election:** **BSD-3-Clause** (required for GPLv3 compatibility)
- **Texts:** [`LICENSE`](androidApp/src/main/cpp/zstd/LICENSE), [`COPYING`](androidApp/src/main/cpp/zstd/COPYING)
- **Details:** [`README.md`](androidApp/src/main/cpp/zstd/README.md)

Used to decompress board manifests downloaded from Blossom relays.

### llama.cpp / ggml (b11396) — The ggml authors

- **Location:** not stored in the repository. CMake fetches the pinned release
  archive (SHA-256 `fce45a07…6c1f72`) at build time, see
  [`androidApp/src/main/cpp/vision/CMakeLists.txt`](androidApp/src/main/cpp/vision/CMakeLists.txt),
  and links it statically into `libcruxcoach-vision.so`.
- **Upstream:** https://github.com/ggml-org/llama.cpp
- **License:** MIT. Included third-party code: stb_image (public domain),
  miniaudio (public domain or MIT-0), xxHash (BSD-2-Clause), SHA-1 and
  SHA-256 (public domain), subprocess.h (Unlicense), rotate-bits (MIT).

Runs the on-device food photo model (FEAT-069) in the app's `:vision`
process.

### MoonBoard hold-set cell map — BoardSesh

- **Location:** [`MoonBoardHoldSets.kt`](shared/src/commonMain/kotlin/com/cruxcoach/domain/board/MoonBoardHoldSets.kt)
- **Upstream:** https://github.com/boardsesh/boardsesh —
  `MOONBOARD_CELL_SETS` and `MOONBOARD_SETS` in
  `packages/shared/board-config/src`
- **License:** Apache License 2.0
- **License text:** https://www.apache.org/licenses/LICENSE-2.0
- **Distribution form:** the mapping data (hold-set ids, product names, and
  which grid cell belongs to which set, for all seven MoonBoard layouts) is
  transcribed into Kotlin literals; no BoardSesh code is copied.

Used to show which holds a MoonBoard hold set covers, and to derive the
`climbs.hsm` hold-set mask for locally authored and peer-received MoonBoard
climbs (FEAT-049).

### Hold segmentation pipeline — BoardSesh

- **Location:** [`SegPipeline.kt`](shared/src/commonMain/kotlin/com/cruxcoach/domain/spraywall/detect/SegPipeline.kt)
- **Upstream:** https://github.com/boardsesh/boardsesh — `packages/shared/hold-detection/src`
  (`tiles.ts`, `decode.ts`, `outline.ts`, `nms.ts`, `candidates.ts`)
- **License:** Apache License 2.0
- **License text:** https://www.apache.org/licenses/LICENSE-2.0
- **Changes:** ported to Kotlin; a resampler replaces libvips; a score floor
  below the threshold keeps unsure holds for the sensitivity slider; the ring
  point limit is a setting.

Turns the hold segmentation model's output into spray-wall holds with their
outlines (FEAT-078).

### Buzz protocol constants and event shapes — Block, Inc. and the Buzz contributors

- **Location:** [`shared/src/commonMain/kotlin/com/cruxcoach/communityclient/`](shared/src/commonMain/kotlin/com/cruxcoach/communityclient/)
  and its tests in `shared/src/commonTest/kotlin/com/cruxcoach/communityclient/`
- **Upstream:** https://github.com/block/buzz at commit `d676c7b8db30ccc15611b9ef51ed9c6f2e8a954a`
  (`crates/buzz-core/src/kind.rs`, `NOSTR.md`, `docs/nips/NIP-CL.md`, `docs/nips/NIP-CW.md`, `mobile/lib/`)
- **License:** Apache License 2.0
- **License text:** https://www.apache.org/licenses/LICENSE-2.0
- **Distribution form:** event kind numbers, tag layouts and the documented example events are
  transcribed into Kotlin; no Buzz code is copied. The client is written from the protocol
  documentation (see [`docs/community/PROTOCOL.md`](docs/community/PROTOCOL.md)).

Used by the in-app community (Settings → Community) to talk to the CruxCoach community server.

---

## Bundled Assets

### Kilter Board layout images

- **Location:** [`androidApp/src/main/assets/board_images/`](androidApp/src/main/assets/board_images/)
- **Files:** `board_7.webp`, `board_8.webp`, `board_10.webp`, `board_14.webp`, `board_27.webp`, `board_28.webp`
- **Source:** extracted from the Kilter Board app's own data files
  (`product_sizes.image_filename`) and re-encoded as WebP.
- **Rights holder:** Kilter Grips, LLC (formerly Aurora Climbing)
- **Basis for bundling:** referential / interoperability use under
  § 23(1) No. 3 MarkenG (DE) and analogous nominative fair-use doctrines —
  see [`LEGAL.md`](LEGAL.md#bundled-kilter-layout-images).
- **Details:** [`board_images/README.md`](androidApp/src/main/assets/board_images/README.md)
- **Takedown:** Kilter Grips, LLC (or a prior rights holder) may request
  removal or replacement at any time via the contacts in
  [`SECURITY.md`](SECURITY.md). Requests will be handled promptly.

### MoonBoard 2010 and Mini MoonBoard 2025 layout images

- **Location:** [`androidApp/src/main/assets/board_images/`](androidApp/src/main/assets/board_images/)
- **Files:** `moonboard_2010_*.png`, `mini_moonboard_2025_*.png`
- **Source:** extracted unchanged from the official MoonBoard Android app
  (`1.3.56`); one board plate plus the fixed transparent hold layers for each
  complete configuration.
- **Rights holder:** Moon Climbing Ltd
- **Basis for bundling:** referential offline visualization and hardware
  interoperability; see [`LEGAL.md`](LEGAL.md#bundled-moonboard-layout-images).
- **Details:** [`board_images/README.md`](androidApp/src/main/assets/board_images/README.md)
- **Takedown:** Moon Climbing Ltd may request removal or replacement at any
  time via the contacts in [`SECURITY.md`](SECURITY.md). Requests will be
  handled promptly.

### Aurora-family board layout images

- **Location:** [`board_images/`](androidApp/src/main/assets/board_images/) —
  `tension/`, `grasshopper/`, `decoy/`, `soill/`, `touchstone/`
- **Files:** `board_<product_size_id>.webp` per board (Tension 1–9,
  Grasshopper 2–6, Decoy 1–3, So iLL 1–2, Touchstone 1)
- **Source:** extracted from each board's official Aurora Climbing app
  (`com.auroraclimbing.*`) — the `product_sizes_layouts_sets` image for the
  dominant layout's base hold set — and re-encoded as WebP.
- **Rights holders:** the respective board makers (Tension Climbing,
  Grasshopper, Decoy, So iLL, Touchstone Climbing); apps published on the
  Aurora Climbing platform.
- **Basis for bundling:** referential / interoperability use under
  § 23(1) No. 3 MarkenG (DE) and analogous nominative fair-use doctrines —
  see [`LEGAL.md`](LEGAL.md#bundled-aurora-family-layout-images).
- **Details:** [`board_images/README.md`](androidApp/src/main/assets/board_images/README.md)
- **Takedown:** any rights holder may request removal or replacement at any
  time via the contacts in [`SECURITY.md`](SECURITY.md). Requests will be
  handled promptly (per board).

### Shiny Wall wall images

- **Location:** [`board_images/shinywall/`](androidApp/src/main/assets/board_images/shinywall/)
- **Files:** `board_9401.webp`, `board_9402.webp`, `board_9403.webp`,
  `board_9405.webp`, `board_9406.webp` (Standard Mini, Standard, Max, Full,
  Max Full)
- **Source:** composed by CruxCoach
  ([`scripts/build_shinywall_images.py`](scripts/build_shinywall_images.py))
  from the cut-out hold photos of the official Shiny Wall app (1.1.4),
  placed at each variant's hold positions and encoded as WebP. No logo or
  brand colours.
- **Rights holder:** Shiny Wall (hold photos)
- **Basis for bundling:** referential visualization and hardware
  interoperability; see [`LEGAL.md`](LEGAL.md#bundled-shiny-wall-wall-images).
- **Details:** [`board_images/README.md`](androidApp/src/main/assets/board_images/README.md)
- **Takedown:** Shiny Wall may request removal or replacement at any time via
  the contacts in [`SECURITY.md`](SECURITY.md). Deleting the folder removes
  the images; the app then draws the holds as dots.

These images are **not** covered by the CruxCoach GPLv3 source license.

---

## Bundled Datasets

### BLS 4.0 — Max Rubner-Institut

- **Used in:** food photo recognition, food search and the weekly
  micronutrient estimate (FEAT-069), [`BlsRepository.kt`](androidApp/src/main/java/com/cruxcoach/android/foodvision/BlsRepository.kt)
- **Location:** [`androidApp/src/main/assets/fuel/bls_4_0_macros.tsv`](androidApp/src/main/assets/fuel/bls_4_0_macros.tsv)
- **Source:** Max Rubner-Institut (2025): Bundeslebensmittelschlüssel (BLS),
  Version 4.0 — Deutsche Nährstoffdatenbank. Karlsruhe.
  DOI: [10.25826/Data20251217-134202-0](https://doi.org/10.25826/Data20251217-134202-0),
  download at https://www.blsdb.de
- **License:** CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/);
  attribution is shown in the review screen and the licence list.
- **Modifications:** only energy (kcal), protein, fat, available
  carbohydrate, iron, calcium and vitamin D per 100 g of the 7,140 foods;
  traces and values below the detection limit are stored as zero, missing
  micronutrients stay empty; source and reference columns dropped.
  [`scripts/build_bls_asset.py`](scripts/build_bls_asset.py) rebuilds the
  file from the official archive (its SHA-256 is recorded in the file).

### USDA FoodData Central — SR Legacy

- **Used in:** food search ("US foods"), household measures (cups) and the
  weekly micronutrient estimate (FEAT-069), [`BlsRepository.kt`](androidApp/src/main/java/com/cruxcoach/android/foodvision/BlsRepository.kt)
- **Location:** [`androidApp/src/main/assets/fuel/usda_sr_legacy.tsv`](androidApp/src/main/assets/fuel/usda_sr_legacy.tsv)
- **Source:** U.S. Department of Agriculture, Agricultural Research Service.
  FoodData Central: SR Legacy (April 2018), https://fdc.nal.usda.gov/
- **License:** public domain, published under CC0 1.0; FoodData Central asks
  to be named as the source.
- **Modifications:** energy, protein, fat, available carbohydrate (by
  difference minus fibre), iron, calcium, vitamin D per 100 g and up to five
  household measures per food; [`scripts/build_usda_asset.py`](scripts/build_usda_asset.py).

### Open Food Facts — packaged products

- **Used in:** product search and barcode scan in "Find food" (FEAT-069),
  [`OffRepository.kt`](androidApp/src/main/java/com/cruxcoach/android/foodvision/OffRepository.kt)
- **Location:** [`androidApp/src/main/assets/fuel/off_products.db.zst`](androidApp/src/main/assets/fuel/off_products.db.zst)
  (~17.5 MB SQLite table, zstd; unpacked once on first use, the search index is built on the phone)
- **Source:** https://world.openfoodfacts.org/data (export of the day in `off_products.version`)
- **License:** Open Database License (ODbL) 1.0 for the database, Database
  Contents License (DbCL) 1.0 for its contents; © Open Food Facts contributors.
- **Modifications:** products sold in DE, AT, CH, GB, IE, US, CA, AU or NZ with
  plausible energy, protein, carbohydrate and fat per 100 g; only barcode,
  German and English name, first brand, these values, serving size and region.
  The extract is a derivative database and is offered under the ODbL;
  [`scripts/build_off_asset.py`](scripts/build_off_asset.py) recreates it.

### dontkillmyapp.com — OEM background-killer taxonomy

- **Used in:** [`NotificationReliabilityHelper.kt`](androidApp/src/main/java/com/cruxcoach/android/notification/NotificationReliabilityHelper.kt)
- **Source:** https://dontkillmyapp.com/
- **Maintainer:** Urbandroid Team
- **License:** CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)
- **Scope of use:** Manufacturer/brand → severity classification
  (`NONE` / `MODERATE` / `SEVERE`) and the corresponding OEM autostart-settings
  Activity component names. Underlying package names and intent components are
  functional Android API references; the editorial severity classification is
  reproduced under CC BY-SA 4.0.
- **Modifications:** Adapted into Kotlin enums + Android `ComponentName` lookups;
  not redistributed verbatim.

### @hangtime/climbing-boards — Gym/wall locations GeoJSON

- **Used in:** [`BoardDatabaseImporter.importLocations()`](androidApp/src/main/java/com/cruxcoach/android/data/BoardDatabaseImporter.kt),
  consumed by [`BoardLocationRepository`](shared/src/commonMain/kotlin/com/cruxcoach/data/repository/BoardLocationRepository.kt)
  (board-locations map, FEAT-015).
- **Source:** https://www.npmjs.com/package/@hangtime/climbing-boards
- **License:** Unlicense (public-domain dedication) — no attribution or
  share-alike obligation; GPL-3.0-compatible.
- **Upstream provenance:** Daily mirror of the Kilter PowerSync `global_gyms`
  bucket, augmented with StoreRocket contact data. CruxCoach does not directly
  contact the original sources at runtime; the upstream package builds a
  static GeoJSON which CruxCoach mirrors via the Blossom locations chunk.
- **Scope of use:** Public gym entities (lat/lng, address, name, phone,
  email, website, accessibility, board hardware metadata). No personal
  user data is included.
- **Redistribution basis:** The package is published under the Unlicense
  (public-domain dedication), so it carries no attribution or copyleft
  obligation. Its records are *factual* public-business-directory data about
  commercial gyms — not climbs, user data, or copyrightable expression — for
  which copyright/database protection is thin to none (see the climb-data
  reasoning in `LEGAL.md`). CruxCoach mirrors only this factual location layer
  and never itself accesses any Kilter/Aurora API to obtain it. The upstream
  maintainer derives part of the dataset from Kilter's PowerSync bucket; if a
  rights holder objects to that upstream sourcing, the Take-down path below
  applies and the entire location layer can be dropped without affecting core
  app function.
- **Modifications:** Re-encoded into the SQLite-shaped chunk schema in
  `shared/src/commonMain/sqldelight/board/12.sqm` / `13.sqm`; wall and
  product-size joins are applied at chunk build time, not at app runtime.
- **Take-down:** A gym or rights holder may request removal at any time
  via the contacts in `SECURITY.md`. Requests are forwarded upstream
  to the dataset maintainer where applicable.

### Board geometry — Kilter and Aurora-family boards

- **Used in:** [`BundledBoardGeometry.kt`](androidApp/src/main/java/com/cruxcoach/android/data/BundledBoardGeometry.kt)
  (draws, size-fits and lights community climbs of a board whose catalogue
  was never downloaded or was deleted).
- **Location:** [`androidApp/src/main/assets/board_geometry/`](androidApp/src/main/assets/board_geometry/) —
  one SQLite file each for Kilter, Tension, Grasshopper, Decoy, So iLL and
  Touchstone.
- **Content:** hold positions (`placements`: hole id, set id, x/y), board
  sizes (`product_sizes`: size name such as "12 x 12 with kickboard", edges,
  image file name), layout image references (`board_images`), LED addresses
  (`leds`) and hold-role colours (`placement_roles`). No climbs, user data,
  images or descriptive text.
- **Source:** the same rows CruxCoach already distributes in its signed
  Blossom catalogue chunks (the Kilter `meta` chunk and each Aurora board's
  full chunk), which were taken from each board's official app data. The
  per-board manifest event and chunk SHA-256 are listed in the
  [`README.md`](androidApp/src/main/assets/board_geometry/README.md);
  `scripts/build_board_geometry_assets.py` rebuilds the files.
- **Rights holders:** Kilter Grips, LLC (formerly Aurora Climbing) and the
  respective board makers (Tension Climbing, Grasshopper, Decoy, So iLL,
  Touchstone Climbing).
- **Basis for bundling:** functional hardware reference data about the
  physical boards, the same category CruxCoach already distributes via
  Blossom — see [`LEGAL.md`](LEGAL.md#bundled-board-geometry). CruxCoach
  claims no rights in it; it is not covered by the CruxCoach GPLv3 source
  license.
- **Not bundled:** Quantum (its geometry comes from an authorised eWalls
  snapshot and stays a download).
- **Takedown:** any rights holder may request removal at any time via the
  contacts in [`SECURITY.md`](SECURITY.md); a board can be dropped from the
  bundle without affecting its catalogue download.

### Board geometry — Shiny Wall

- **Used in:** [`BundledBoardGeometry.kt`](androidApp/src/main/java/com/cruxcoach/android/data/BundledBoardGeometry.kt)
  (draws and lights Shiny Wall problems and places holds in the editor; the
  APK is the only source of this geometry).
- **Location:** [`board_geometry/shinywall.sqlite3`](androidApp/src/main/assets/board_geometry/shinywall.sqlite3)
- **Content:** hold positions of the Shiny Wall Standard variants. No
  climbs, user data, images or descriptive text.
- **Source:** a numeric table derived from the Shiny Wall app's own layout
  data for interoperability;
  [`scripts/build_shinywall_geometry.py`](scripts/build_shinywall_geometry.py)
  builds the file. Provenance in the
  [`README.md`](androidApp/src/main/assets/board_geometry/README.md).
- **Rights holder:** Shiny Wall
- **Basis for bundling:** functional hardware reference data — see
  [`LEGAL.md`](LEGAL.md#bundled-board-geometry). CruxCoach claims no rights
  in it; it is not covered by the CruxCoach GPLv3 source license.
- **Takedown:** Shiny Wall may request removal at any time via the contacts
  in [`SECURITY.md`](SECURITY.md).

---

## Downloaded on Request (not in the APK)

### Hold segmentation model "2026-09-18-seg" — BoardSesh

- **Used in:** spray walls (FEAT-078), hold suggestions with outlines, only
  after the user starts the download in the hold editor. Can be removed again
  under Settings → Delete local data.
- **File:** `model-int8.onnx` (RF-DETR-Seg nano, int8), pinned to size and
  SHA-256 in [`HoldModelStore.kt`](androidApp/src/main/java/com/cruxcoach/android/spraywall/HoldModelStore.kt).
  The app downloads it only from the Blossom mirrors of CruxCoach's board
  catalogues, never from BoardSesh's servers; the file is BoardSesh's
  published release, unchanged.
- **License:** Apache License 2.0 (model weights, BoardSesh; RF-DETR code and
  base weights, Roboflow).
- **Training data:** "Climbing Holds and Volumes" v14, Roboflow Universe
  (https://universe.roboflow.com/blackcreed-xpgxh/climbing-holds-and-volumes),
  licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/).
- **Mask teacher:** d12, crux-climbing-hold-segmentation-models v1.0.0
  (https://github.com/d12/crux-climbing-hold-segmentation-models), MIT License.
  Its training data is unclear: the model card says the models were trained
  on climbing-wall images found on the internet and annotated by hand, and
  that the images, their source and their licensing are not published.
- **Runtime:** ONNX Runtime for Android, see [Native Runtime Libraries](#native-runtime-libraries).

### Qwen3.5 2B / 4B vision-language models — Qwen Team, Alibaba Cloud

- **Used in:** food photo recognition (FEAT-069), only after the user starts
  the download in the nutrition screen.
- **Files:** 4-bit GGUF and F16 vision projector converted by Unsloth,
  pinned to exact Hugging Face revisions and SHA-256 in
  [`VisionModels.kt`](androidApp/src/main/java/com/cruxcoach/android/foodvision/VisionModels.kt).
- **License:** Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0).

---

## Map Rendering & Tile Data

### MapLibre Native (Android)

- **Used in:** [`MapView.kt`](androidApp/src/main/java/com/cruxcoach/android/ui/map/MapView.kt),
  [`MapMarkerLayer.kt`](androidApp/src/main/java/com/cruxcoach/android/ui/map/MapMarkerLayer.kt),
  [`MapScreen.kt`](androidApp/src/main/java/com/cruxcoach/android/ui/map/MapScreen.kt) — the
  rendering engine for the board-locations map (FEAT-015).
- **Upstream:** https://github.com/maplibre/maplibre-native
- **License:** BSD 2-Clause (Simplified)
- **License text:** https://github.com/maplibre/maplibre-native/blob/main/LICENSE.md
- **Distribution form:** runtime Maven dependency (`org.maplibre.gl:android-sdk`)
  pulled at build time; not vendored into the repository tree.

### mapbox-android-gestures

- **Used by:** transitive dependency of MapLibre Native, providing
  touch-gesture interpretation for pan/zoom/rotate.
- **Upstream:** https://github.com/mapbox/mapbox-gestures-android
- **License:** Apache License 2.0
- **License text:** https://www.apache.org/licenses/LICENSE-2.0
- **NOTICE:** Apache 2.0 §4(d) requires preserving any `NOTICE` file from
  the dependency. The upstream NOTICE attribution is reproduced via
  [`NOTICE`](NOTICE) at the repository root.
- **Distribution form:** runtime Maven dependency; not vendored.

### OpenFreeMap (vector tile provider)

- **Used in:** [`MapStyleProvider.kt`](androidApp/src/main/java/com/cruxcoach/android/ui/map/MapStyleProvider.kt) — default style URL
  resolves to OpenFreeMap's hosted tiles.
- **Upstream:** https://openfreemap.org/
- **License & terms:** Free for any use, with attribution and the
  request that high-traffic users self-host. The style/schema is
  based on **OpenMapTiles** (BSD-3-Clause).
- **Attribution:** Surfaced in-app via MapLibre's default attribution
  control (`UiSettings.isAttributionEnabled = true`, locked in
  defensively in `MapView.kt`).

### OpenStreetMap (geographic base data)

- **Used as:** the underlying data source for the OpenFreeMap tile
  service above. Every map tile delivered by OpenFreeMap is derived
  from OSM.
- **Upstream:** https://www.openstreetmap.org/
- **License:** Open Database License (ODbL) v1.0
- **License text:** https://opendatacommons.org/licenses/odbl/1-0/
- **Attribution requirement (ODbL §4.3):** A "© OpenStreetMap
  contributors" notice must accompany the produced work. CruxCoach
  satisfies this in two places: (1) the MapLibre default attribution
  control rendered inside the map UI, and (2) this file plus the root
  [`NOTICE`](NOTICE) in the distribution.

---

## Native Runtime Libraries

A Gradle dependency, listed here because its licence asks for its notices.

### ONNX Runtime for Android (1.31.1) — Microsoft

- **Used in:** [`OnnxHoldDetector.kt`](androidApp/src/main/java/com/cruxcoach/android/spraywall/OnnxHoldDetector.kt),
  runs the hold segmentation model above. A Gradle dependency
  (`com.microsoft.onnxruntime:onnxruntime-android`); its native library
  `libonnxruntime.so` ships in the APK.
- **Upstream:** https://github.com/microsoft/onnxruntime (tag `v1.31.1`)
- **License:** MIT License, Copyright (c) Microsoft Corporation.
- **Third-party notices:** the release's
  [`ThirdPartyNotices.txt`](https://github.com/microsoft/onnxruntime/blob/v1.31.1/ThirdPartyNotices.txt)
  (SHA-256 `143764b9…6c83de3`) is reproduced unchanged, after the MIT
  licence, in [`onnxruntime-MIT.json`](androidApp/aboutlibraries/licenses/onnxruntime-MIT.json)
  and shown on the in-app licence screen.
- **Telemetry:** off. The manifest removes the runtime's
  `TelemetryInitializer` provider, and the app switches the runtime's
  telemetry off before its first session.

---

## Build-Time Bundled Libraries

### Core-library desugaring (desugar_jdk_libs)

- **Used in:** core-library desugaring for the `androidApp` module
  ([`androidApp/build.gradle.kts`](androidApp/build.gradle.kts) —
  `isCoreLibraryDesugaringEnabled` plus the `coreLibraryDesugaring(...)`
  dependency). Backports modern `java.*` APIs (e.g. `java.time`,
  `SequencedCollection`) to the `minSdk = 26` device range so the app runs on
  older Android versions without per-call `SDK_INT` guards.
- **Upstream:** https://github.com/google/desugar_jdk_libs
- **License:** GNU General Public License, version 2, with the Classpath
  Exception (SPDX `GPL-2.0-with-classpath-exception`). The library is derived
  from OpenJDK; the Classpath Exception explicitly permits linking/bundling it
  into an independent work, so it imposes no GPL obligations on CruxCoach itself.
- **License text:** GPLv2 — https://www.gnu.org/licenses/old-licenses/gpl-2.0.html;
  the combined GPLv2 + Classpath Exception is published with the project at
  https://github.com/google/desugar_jdk_libs (see its `LICENSE`).
- **Distribution form:** not vendored into the repository tree; the backported
  implementations are compiled into the app's DEX by D8/L8 at build time (the
  `l8DexDesugarLibRelease` task) and therefore ship inside the APK.

---

## Notes for Maintainers

When vendoring a new third-party source tree:

1. Place sources under a dedicated directory (e.g. `androidApp/src/main/cpp/<name>/`).
2. Copy the upstream `LICENSE` (and any other required notice files) verbatim
   into that directory.
3. Add a `README.md` documenting upstream URL, version, import date, and
   license election (if dual-licensed).
4. Add an entry to this file linking to the texts and stating the election.
5. Add an entry to [`NOTICE`](NOTICE) if attribution is required by the license.
6. Add a library (and, for a non-standard text, a license) JSON under
   [`androidApp/aboutlibraries/`](androidApp/aboutlibraries/): the in-app
   license list (About → Open-source licenses) is generated from Gradle
   dependencies and cannot see vendored code on its own.

When bundling a third-party asset (image, font, model, dataset):

1. Keep an attribution entry in this file with source, license, and any
   restrictions on redistribution.
2. If the license requires it, surface the attribution in the app's about /
   credits screen (a JSON under `androidApp/aboutlibraries/`, as above).
