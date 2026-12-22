# CruxCoach

> **Release status:** the published app is always the newest
> [release](https://github.com/CruxCoach/CruxCoach/releases/latest); that link
> follows every release, so this page names no version of its own. Features
> marked with a version below shipped in that version; `main` may carry work
> that no release contains yet ([changelog](CHANGELOG.md)). Competitions,
> separate key-custody/personal-sharing work and BoardCell/FIPS mesh are not
> integrated. Start with the
> [documentation index](docs/README.md) and core concepts
> ([English](docs/en/CORE_CONCEPTS.md) · [Deutsch](docs/de/CORE_CONCEPTS.md)).

Open-source multi-board climbing and training app for Android.

**Primary repository, issues, pull requests, CI and releases:** [GitHub](https://github.com/CruxCoach/CruxCoach).
[Codeberg](https://codeberg.org/CruxCoach/CruxCoach) is a secondary release mirror: every release
tag, signed APK and SHA-256 sidecar is mirrored there, but its branches are not kept current.

Browse climbs, control supported LED boards over Bluetooth, play training playlists, import your Kilter, MoonBoard or Shiny Wall logbook, train and eat for climbing (beta), track your progress and talk to other climbers in the community — with no mandatory account, no ads and full control over your data.

## 📲 Get the app

<p align="center">
  <a href="https://zapstore.dev/apps/com.cruxcoach.android">
    <img src="https://img.shields.io/badge/Zapstore-recommended-7c3aed?style=for-the-badge&logo=android&logoColor=white" alt="Install via Zapstore">
  </a>
  &nbsp;
  <a href="https://github.com/CruxCoach/CruxCoach/releases/latest">
    <img src="https://img.shields.io/badge/GitHub-latest_APK-24292f?style=for-the-badge&amp;logo=github&amp;logoColor=white" alt="Download latest APK from GitHub (primary)">
  </a>
  &nbsp;
  <a href="https://codeberg.org/CruxCoach/CruxCoach/releases/latest">
    <img src="https://img.shields.io/badge/Codeberg-APK_mirror-2185d0?style=for-the-badge&amp;logo=codeberg&amp;logoColor=white" alt="Download APK from the Codeberg mirror">
  </a>
  &nbsp;
  <a href="#building-from-source">
    <img src="https://img.shields.io/badge/Source-build_yourself-374151?style=for-the-badge&logo=gnu&logoColor=white" alt="Build from source">
  </a>
  &nbsp;
  <a href="https://cruxcoach.org/">
    <img src="https://img.shields.io/badge/Website-cruxcoach.org-e07a4f?style=for-the-badge&logo=firefoxbrowser&logoColor=white" alt="cruxcoach.org">
  </a>
</p>

<p align="center">
  <em>
    <a href="https://zapstore.dev/apps/com.cruxcoach.android">Zapstore</a> auto-updates, Nostr-native, verifiable builds &middot;
    <a href="https://github.com/CruxCoach/CruxCoach/releases/latest">GitHub</a> is the primary release source;
    <a href="https://codeberg.org/CruxCoach/CruxCoach/releases/latest">Codeberg</a> mirrors the identical APK and <code>.apk.sha256</code> sidecar &middot;
    <a href="#building-from-source">Source build</a> from a chosen tag or commit<br>
    Project site: <a href="https://cruxcoach.org/">cruxcoach.org</a> &middot;
    <a href="https://cruxcoach.org/boards/">board locations map</a>
  </em>
</p>

<p align="center">
  <img src="docs/screenshots/board-browser.png" alt="Board Browser" width="220">&nbsp;&nbsp;
  <img src="docs/screenshots/climb-detail.png" alt="Climb Detail" width="220">&nbsp;&nbsp;
  <img src="docs/screenshots/hold-search.png" alt="Hold Search" width="220">&nbsp;&nbsp;
  <img src="docs/screenshots/heatmap.png" alt="Heatmap" width="220">
</p>

> **First-time sideload from GitHub or Codeberg?** Android Settings → Apps → *Special app access* → *Install unknown apps* → enable for your browser or file manager. The signing certificate is stable across releases, so future updates install on top without re-enabling.

---

## What makes it different

**Custom LED Colors** — Choose your own hold colors on the Kilter Board. Different colors for start, hand, foot, and top holds. Visible to everyone around you.

**LED Effects** — Make the lit holds of a Kilter Board climb move: pulse, strobe, or a slow rainbow. Flashing options change color at most three times a second. Contributed by dapeebb.

**Nearby Sharing** — Share the current climb or active playlist state with nearby CruxCoach users over Bluetooth. No internet is required.

**Your Data, Your Device** — Logbook and other personal records use an encrypted local database; local climb drafts also exist in the unencrypted board database. Decentralized identity via [Nostr](https://nostr.com) — no email, no password, no central account server. No user tracking, no ads. Official builds can send an identifier-free aggregate update count only after an APK has been fully downloaded and cryptographically verified; it is disclosed and can be disabled under *Settings → App updates*.

---

## All Features

- **680,000+ catalogue climbs** across Kilter, MoonBoard, Shiny Wall, Tension, Grasshopper, Decoy, So iLL and Touchstone, with filters for grade, angle, quality, moves and setter — plus a combinable status filter (*New / Tried / Sent*, counted per angle since 0.2.6), an *ungraded-only (projects)* mode, ignored climbs and board-fit filtering
- **Variable climb angle** *(0.2.0+)* — pick the angle to browse, send, or log a climb at across every angle the board physically supports, not only the angles that already have community stats; the original setter's angle is shown as info
- **MoonBoard support** *(0.2.0+)* — browse and light MoonBoard 2010, 2016, Masters 2017, Masters 2019, Mini 2020, 2024 and Mini 2025; choose mounted hold sets and LED position, and import the official Moon logbook directly from the installed app or from CSV
- **Quantum Board support** *(0.2.2+, experimental)* — browse and control Quantum walls. Every route on the wall is a dot in its colour, up to four at once, and a climb whose holds are taken waits and lights by itself once they are free *(0.2.6+)*; a filter shows the climbs that still fit next to them. Not yet tested on a real Quantum board; a lit route may not show as confirmed
- **More boards** *(0.2.0+)* — Tension, Grasshopper, Decoy, So iLL and Touchstone work like Kilter: browse the catalogue, render climbs, read the hold heatmap, send to the board over Bluetooth, and set your own climbs. Pick one in Settings
- **Board-Locations Map** *(0.2.0+)* — interactive world map of every known Kilter **and MoonBoard** installation, with filters for board brand, layout, country, public-vs-private, adjustability and size; tap a marker for contact details and a direct link into the climbs that fit that exact board
- **Find-your-gym board picker** *(0.2.0+)* — set the right board configuration in Settings by searching for your gym, no product-size codes to memorise; always-on board-fit filter then narrows the catalog to climbs your board can actually do
- **BLE board control** — light supported Kilter/Aurora, MoonBoard and Quantum controllers, with manual or automatic send modes and direct reconnect to the last board
- **Playable playlists** *(0.2.2+)* — turn favourites or custom lists into guided sessions with ordering, repeats, rests, one-tap logging and a final summary, or generate a session from your logbook
- **CruxRelay** *(0.2.2+)* — keep CruxCoach connected to the physical board while compatible board apps send climbs through it
- **Log ascents** with grade opinions, attempts, and notes
- **Community** *(0.2.6+)* — the CruxCoach community in the app: rooms, forums, threads, direct messages, pictures and search, with an account of its own and notifications without Google services. Nothing in it is end-to-end encrypted ([what the server sees](SECURITY.md#community-client-and-account))
- **Training & nutrition** *(0.2.5+, beta)* — a suggestion for today from your week plan, morning check-in and recent climbing; guided workouts with an exercise library, performance values and progression; an injury mode and a comeback plan ([intended purpose](#training-aid-not-a-medical-device)); body values and a food diary with barcode, search and on-device photo logging, and an import from Waistline *(diary since 0.2.6)*. The data lives in an encrypted database on the phone; injuries, illness pauses and the comeback diary go into an export or backup only when you switch them on
- **History (*Verlauf*)** *(0.2.0+)* — the climbs you sent to the board, recorded automatically when you push one over Bluetooth; each entry shows which board it was sent on, mirrored sends are flagged, and you can multi-select and delete entries
- **Hold Search** — tap holds on the Kilter Board to find climbs that use them
- **Heatmap** — visualize hold popularity by type, sends, or all climbs, with a per-board selector to read the hold heatmap for each board you have logged on
- **Kilter, MoonBoard and Shiny Wall logbook import** — Kilter through your account; Shiny Wall through your Shiny Wall account (*0.2.5+*, read-only: logbook, favourites and lists; the sign-in runs on Google Firebase, Google sign-in accounts can't connect); MoonBoard from the installed app or an official CSV export
- **Statistics** — grade progression, difficulty trends, favorite angles; *(0.2.5+)* a logbook overview card, tries until the send, boards compared, and a recap of each day or timed session to share as an image
- **Year in review** *(0.2.5+)* — your climbing year across all boards as pages to tap through, each shareable as an image without your name, problem names or exact dates unless you switch them on; computed on the phone, nothing is uploaded
- **PaintBox** *(0.2.5+)* — paint pictures on your board's LEDs, every hold a pixel, sent once or live; a photo can become hold colors (contributed by Hugie)
- **Board size check** *(0.2.5+)* — not sure which Kilter or Aurora-family size your board is? Light a few marked holds and compare
- **Data exchange** — JSON and CSV ZIP export/import for logbook data, private climb notes, lists/playlists and own climbs; readable Excel export for spreadsheets
- **Encrypted cloud backup** *(0.1.3+, opt-in)* — your climbing data encrypted on-device, mirrored across the open Nostr network and Blossom storage servers. The maintainer cannot decrypt it; only your CruxCoach Account key can. Survives app uninstall + device transfer.
- **App-share QR code** — share CruxCoach with nearby climbers by QR
- **Reliable notifications** — guided setup for Android battery and autostart restrictions to improve delivery of dev-DMs and sync updates
- **In-app auto-updater** — verifiable APK updates with TOFU certificate pinning (auto-disabled on Zapstore installs)
- **In-app developer contact** via encrypted Nostr DMs

### Training aid, not a medical device

The plan is a training aid, not a medical device. CruxCoach's comeback plans are training aids for climbers. They help you plan and log a gradual return to climbing load after a break or an injury, using general load stages published in climbing-medicine literature. They do not diagnose, assess, treat or monitor injuries, do not decide when an injury has healed, and are not a medical device. If you have warning signs, or are unsure what the injury is, see a doctor or physiotherapist. If a professional has given you a plan, follow theirs.

---

## Download

| Channel | When to pick it | Trade-off |
|---|---|---|
| **[Zapstore](https://zapstore.dev/apps/com.cruxcoach.android)** | You already use Zapstore, want hands-off auto-updates and Nostr-native verifiable builds | Requires the Zapstore client app installed |
| **[GitHub release APK](https://github.com/CruxCoach/CruxCoach/releases/latest)** | Primary direct download, no app-store dependency, full SHA-256 transparency | Manual install + updates (or opt into the in-app updater under *Settings → App updates*) |
| **[Codeberg release mirror](https://codeberg.org/CruxCoach/CruxCoach/releases/latest)** | Secondary download when GitHub is unavailable or you prefer Codeberg | Identical signed APK and SHA-256 sidecar |
| **[Source build](#building-from-source)** | You want to read / patch the code first | Requires Android SDK + NDK and a few minutes |

### Verifying the APK

Each GitHub release and its Codeberg mirror ships an `*.apk.sha256` sidecar next to the identical APK asset. After downloading both into the same folder:

```bash
sha256sum -c CruxCoach-v*.apk.sha256
```

Expected output: `CruxCoach-vX.Y.Z.apk: OK`, with the version you downloaded. The signing certificate is the same across releases — Android refuses installs from a different cert, which is your second integrity check on top of the SHA-256.

### Updating

- **Zapstore**: handled by the Zapstore client.
- **GitHub/Codeberg APK + in-app updater**: open *Settings → App updates → Check for updates*. CruxCoach checks the configured release sources and verified mirrors, then installs only an APK whose SHA-256 and signing certificate match.
- **Source build**: choose the intended tag or commit and follow [contributor setup](CONTRIBUTING.md#development-setup). A local build is not an official signed release.

---

## Building from Source

```bash
git clone https://github.com/CruxCoach/CruxCoach.git
cd CruxCoach
bash scripts/setup_dev_env.sh   # installs JDK 17, Android SDK, NDK, CMake (Debian/Ubuntu)
source ~/.bashrc                # or ~/.zshrc
./gradlew :androidApp:assembleDebug
```

The APK is at `androidApp/build/outputs/apk/debug/androidApp-debug.apk`.

For signing, testing, and full setup details see [CONTRIBUTING.md](CONTRIBUTING.md#development-setup).

---

## Architecture

| Layer | Technology |
|-------|-----------|
| Language | Kotlin (shared + Android) |
| UI | Jetpack Compose + Material 3 |
| Database | SQLDelight (board data) + SQLCipher (personal data) |
| DI | Hilt |
| Async | kotlinx-coroutines |
| Serialization | kotlinx-serialization |
| Navigation | Jetpack Navigation Compose |
| BLE | Android BLE API (Nordic UART Service) |
| Nostr | Quartz (Vitor Pamplona) |
| Background | WorkManager |

Domain logic lives in a shared Kotlin Multiplatform module. See [CONTRIBUTING.md](CONTRIBUTING.md#project-structure) for the full project structure.

---

## Board Compatibility

Currently supported:

- **Kilter Board** — all sizes and angles (catalogue, BLE send, logbook, climb authoring).
- **MoonBoard** — 2010, 2016, Masters 2017, Masters 2019, Mini 2020, 2024 and Mini 2025 (catalogue, BLE send, logbook import and CruxCoach-community climb authoring). The 2024 set carries BoardSesh-community problems only for now — no official catalogue yet.
- **Tension, Grasshopper, Decoy, So iLL, Touchstone** — catalogue browse, render, hold heatmap, BLE send, and CruxCoach-community climb authoring (these share the Aurora protocol with Kilter).
- **Shiny Wall** *(0.2.5+)* — Standard walls (Mini, Standard, Max, Full, Max Full): catalogue browse with its categories, BLE send, hold heatmap, your own problems, read-only logbook import through your Shiny Wall account.
- **Quantum Board** *(experimental)* — catalogue browse, BLE send and the routes lit on the wall, read back from it. Controller capabilities and the selected model are checked before sending. Not yet tested on a real Quantum board: a lit route may not show as confirmed.

> Primarily tested on the Kilter 12x12 Original layout and MoonBoard 2016. Other sizes/variants should work but are less tested — feedback welcome!

See [LEGAL.md](LEGAL.md) for our position on interoperability and data usage.

---

## Data & Privacy

**Board database** — community-created content distributed via Nostr Blossom. Content-addressed and verifiable by any client. See [LEGAL.md](LEGAL.md).

**Personal records** — the logbook and related records use SQLCipher, with database key material protected by Android Keystore. BoardDB also holds local drafts and is unencrypted; see [storage boundaries](docs/en/CORE_CONCEPTS.md#local-first-storage-and-sync).

**Optional cloud backup** *(off by default)* — when you turn it on, your structured backup is encrypted on the device with a random data key wrapped for your Nostr identity, then mirrored across the open Nostr network and Blossom storage servers. No single provider holds a usable copy. Saving your CruxCoach Account key once is what makes the backup recoverable on any other device — see [SECURITY.md](SECURITY.md#encrypted-cloud-backup-feat-002-013) for the full threat model.

**Community** *(0.2.6+, optional)* — runs on the project's own community server. It is not end-to-end encrypted: whoever operates the server can read every message, private rooms and direct messages included. By default the community gets a key of its own, so its members do not see your public CruxCoach profile. See [SECURITY.md](SECURITY.md#community-client-and-account).

**Your identity** — a Nostr key pair. No central server can lock you out. The same key pair that is your CruxCoach Account encrypts your cloud backup, so saving it once protects both.

**Anonymous update counter** — in official endpoint-enabled builds, this setting is on by default and can be disabled persistently under *Settings → App updates*. After the in-app updater fully downloads an APK and verifies both its SHA-256 and signing certificate, the app makes at most one best-effort dispatch attempt per target version containing only that version and the configured source that served it. It creates no device, installation, account, Nostr, advertising, session, or event identifier; ordinary/fork builds have an empty endpoint unless their builder explicitly configures one. There is no retry, and failure can never affect update checking, verification, download readiness, or installation. The first-party backend immediately folds accepted requests into UTC-day aggregates, retains no raw event, request header, IP address, User-Agent, referrer, or exact timestamp, and retains the identifier-free daily aggregates and repository history without a fixed deletion period. This counts verified updater APKs, not people or successful PackageInstaller completions; Zapstore-managed store updates are excluded. See the [complete client, backend, and retention contract](docs/anonymous-update-metrics.md) and the public [privacy notice](https://cruxcoach.org/privacy.html).

---

## Community

Talk to the developers and other climbers, test new builds first and help shape what comes next. Since
0.2.6 the community is in the app: *Settings → Community*. You can also
[join with Buzz](https://community.cruxcoach.org/join), a separate app for Android, iPhone and desktop.
The community speaks English.

## Contributing

We welcome contributions! See [CONTRIBUTING.md](CONTRIBUTING.md) for bug reporting, dev setup, coding standards, and PR guidelines.

For implementation guidance and source links, start at the [documentation index](docs/README.md). [Feature specs](docs/specs/README.md) preserve proposals and historical decisions; their target folders do not prove a feature shipped.

## Security

Found a vulnerability? See [SECURITY.md](SECURITY.md) for responsible disclosure.

## Legal

CruxCoach is not affiliated with Kilter, LLC or Aurora Climbing. See [LEGAL.md](LEGAL.md).

---

## Support

- **Bug Reports**: [GitHub Issues](https://github.com/CruxCoach/CruxCoach/issues) or in-app via Settings
- **Donate** (upstream maintainer): Lightning `npub1uadpshqpn5ysf82lev8zngkvn07szmkq7mvf9lyc7ml7qxq6fqxsmrqt2s@npub.cash`

  <img src="docs/lightning-qr.png" alt="Lightning: npub1uadpshqpn5ysf82lev8zngkvn07szmkq7mvf9lyc7ml7qxq6fqxsmrqt2s@npub.cash" width="220">

  > Forks: this address routes to the upstream maintainer. Replace it via
  > `local.properties` before publishing your build — see
  > [CONTRIBUTING.md → Customizing for forks](CONTRIBUTING.md#customizing-for-forks).

---

## Project site

[**cruxcoach.org**](https://cruxcoach.org/) — screenshots, the privacy architecture in
full, and the FAQ people actually ask before installing.

- [Board locations map](https://cruxcoach.org/boards/) — 2,800+ Kilter, MoonBoard,
  Tension and other venues worldwide, searchable by gym, city or country
  ([plain text directory](https://cruxcoach.org/boards/list.html) for non-JS clients)
- [Coming from the Kilter app?](https://cruxcoach.org/kilter-board-app-alternative.html) —
  migration and alternative guide
- [MoonBoard app](https://cruxcoach.org/moonboard-app.html) ·
  [Tension Board app](https://cruxcoach.org/tension-board-app.html)
- [Privacy notice](https://cruxcoach.org/privacy.html) — what the site and the app do
  and do not send

---

## License & Trademark

- **Code**: [GNU General Public License v3.0](LICENSE) — Copyright (C) 2025-2026 CruxCoach Contributors.
- **Name + logo**: Reserved — see [TRADEMARK.md](TRADEMARK.md). Forks distributing modified binaries to a wide audience must rename and replace the launcher icon.
- **Bundled & vendored third-party components**: see [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and [NOTICE](NOTICE).
