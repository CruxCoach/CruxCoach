# CruxCoach documentation

Start with [the app overview](../README.md), then choose a guide below.

## What state does this describe?

The guides describe the source tree they are in. The published app is always the
newest [release](https://github.com/CruxCoach/CruxCoach/releases/latest). A
version in Gradle, a spec folder or a merged code change is not evidence of
publication; the [changelog](../CHANGELOG.md) says what each release contains.

| Label | Meaning here |
|---|---|
| Implemented | Present in this source tree; not necessarily released or device-validated |
| Published | Included in an actually distributed release; confirm release artifacts and receipts |
| Proposed | Design or work on a separate branch; no promise that this tree contains it |
| Historical / archived | Retained context for an earlier design, experiment or operating environment |

Competitions, the separate key-custody and personal-sharing work, and
BoardCell/FIPS mesh are **not integrated**. Existing nearby BLE sharing and LAN
app/catalogue transfer are distinct from those proposals. See
[release and CI status](RELEASE_GITHUB.md).

## Read by task

| Task | Start here |
|---|---|
| Understand boards, climbs, logs, filters and playlists | Core concepts: [English](en/CORE_CONCEPTS.md) · [Deutsch](de/CORE_CONCEPTS.md) |
| Understand training, nutrition and the comeback plan (0.2.5) | [Core concepts: training and nutrition](en/CORE_CONCEPTS.md#training-and-nutrition-025), specs [FEAT-066–072](specs/INDEX.md) |
| Know what a weight or count field in Training refers to | [English](en/TRAINING_WEIGHTS.md) · [Deutsch](de/TRAINING_WEIGHTS.md) |
| Check the training suggestions over weeks with simulated athletes | [Training simulation](en/TRAINING_SIMULATION.md) |
| Find implementation and architectural boundaries | [Source map and architecture](en/CORE_CONCEPTS.md#source-map) |
| Design app flows and interfaces | [UI/UX design guide](../design.md) |
| Paint and save LED pictures | PaintBox: [English](en/PAINTBOX.md) · [Deutsch](de/PAINTBOX.md) |
| Make a contribution or orient an agent | [CONTRIBUTING](../CONTRIBUTING.md) and mandatory [AGENTS](../AGENTS.md) |
| Choose focused checks for a change | [Testing](testing.md) |
| Test a whole release, from the freeze to after publication | [Testing a release](releases/TESTING_GUIDE.md), [empty test record](releases/TEST_RECORD_TEMPLATE.md) |
| See what was tested for a release, and what was not | Records: [0.2.6](releases/0.2.6-test-record.md), [0.2.4](releases/0.2.4-pre-release.md), [0.2.3](releases/0.2.3-pre-release.md) |
| Understand release authority and migration state | [Release and CI](RELEASE_GITHUB.md), [key rotation](KEY_ROTATION.md) |
| Review privacy and trust | [Security](../SECURITY.md), [Nostr architecture](nostr-architecture.md), [update metrics](anonymous-update-metrics.md) |
| Work on board interoperability | [Quantum layers](QUANTUM_MULTI_CLIMB.md), [climbs side by side](CLIMBS_SIDE_BY_SIDE.md), [LAN share contract](en/LOCAL_SHARE_CONTRACT.md) |
| Find proposals and their decisions | [Spec guide](specs/README.md) and [FEAT registry](specs/INDEX.md) |
| Read release history | [Changelog](../CHANGELOG.md), [release notes](../RELEASE_NOTES.md) |

## Historical and proposed architecture

These documents retain their original paths so existing links and decisions
remain usable. Their statements about “current” mesh behavior refer to the
examined experimental branch, not to this release line.

- FIPS comparison: [Deutsch](de/FIPS_MESH_ARCHITECTURE_COMPARISON.md) · [English](en/FIPS_MESH_ARCHITECTURE_COMPARISON.md)
- [BoardCell design](specs/0.2.3/OFFLINE-BOARDCELL-FIPS-ARCHITECTURE.md) and [experimental device protocol](FIPS_DEVICE_TEST_PROTOCOL.md)
- [Competition design](specs/0.2.3/FEAT-058-competitions.md) and its linked contracts/decision register
- [iOS feasibility](IOS_BOARD_ACCESS.md), [Myco/FIPS research](research/2026-08-12-myco-fips-evaluation.md)

## Maintaining this guide

Code and schemas establish implementation; release artifacts establish
publication; specs record intent. Keep those claims separate. The
[registry](specs/INDEX.md) preserves known FEAT-ID collisions: cite full paths
when an ID is ambiguous. Historical frontmatter is not a release checklist.

New reader guides have paired [English](en/README.md) and [German](de/README.md)
versions. Existing technical contracts stay at established paths; do not
create duplicate normative copies merely to fill a language directory.

Historical specs have not all been revalidated line by line. What was checked on
a phone or at a wall is in the test record of the release, not in these guides.
This documentation does not authorize publication.
