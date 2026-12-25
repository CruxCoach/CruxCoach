# CruxCoach <version> test record

Copy this file to `docs/releases/<version>-test-record.md` and fill it in while you test. The checks and
their ids are in the [testing guide](TESTING_GUIDE.md). This file is public: no serial numbers, addresses,
accounts, servers or people.

## Result

- **Verdict:** ready / ready with the known gaps below / not ready
- **Tested commit:** `<sha>` (last commit of the release branch when the record was closed)
- **Compared with:** `<last version>`
- **Period:** <first day> to <last day>
- **Version of the guide:** short / full

| Passed | Failed | Fixed | Blocked | Not run |
|---|---|---|---|---|
| 0 | 0 | 0 | 0 | 0 |

## Never left out

Fill in every line, also with "not done". What is not done belongs into the verdict and under "Not tested".

| What | Guide | Result | Checks |
|---|---|---|---|
| Update from the last release, with data | U1 to U5 | | |
| Update straight from older releases: <which> | U8 | | |
| Update inside the app, from the last release | R7 | | |
| Encrypted backup: back up, restore, one from the last release | D2 | | |
| Share offline, both directions with the last release | D3 | | |

## Not tested

The most important part. Everything that was blocked or left out, why, and what could be wrong because of it.

| Id | What | Why not | What it could mean |
|---|---|---|---|
| | | | |

## Setup

| Phone | Android | Language | Font | Navigation | Google services |
|---|---|---|---|---|---|
| | | | | | |

- **Builds:** last release and release head as debug builds with the same id; minified build of `<sha>`
- **Boards:** real / simulated: which
- **Test data:** <entries, boards, years>

## What this release changes

One line per change since the last release, with the risk for somebody who updates and the checks that cover it.

| Change | Risk | Checks |
|---|---|---|
| | | |

## Findings

| No. | Severity | What happens | Steps | State |
|---|---|---|---|---|
| 1 | blocker / high / medium / low | | | fixed in #… / open / accepted, because … |

## Checks

Kinds: phone, wall, simulated board, unit test, CI, script, code reading. Results: PASS, FAIL,
FIXED (#…), BLOCKED (reason), NOT RUN (reason). A check repeated after a fix gets a new row.

| Id | Kind | Commit | What was done | Expected | Result | Evidence | Time (UTC) |
|---|---|---|---|---|---|---|---|
| U1 | | | | | | | |

## After publication

| Check | Result | Time (UTC) |
|---|---|---|
| Update from the last release through the app itself | | |
| Update through the app store | | |
| Fresh install from the download page, checksum | | |
| Every channel names the new version | | |
| Reports after three days | | |

## For the next release

What this run taught us: checks to add to the guide, traps, things that took too long.
