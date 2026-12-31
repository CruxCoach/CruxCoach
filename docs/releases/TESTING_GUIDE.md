# Testing a release

How a CruxCoach release is tested, from the freeze until a few days after publication. The guide is the
same for every release. What was tested for one release, and what was not, goes into that release's
record: copy [the template](TEST_RECORD_TEMPLATE.md) to `docs/releases/<version>-test-record.md`.

For focused tests while you develop, see [testing.md](../testing.md).

**Three rules**

1. **Only what somebody saw counts.** A check is passed when a person or a tool observed the expected
   result on the named commit. Reading the code is a check of its own kind and is written down as such.
2. **What was not tested is written down too**, with the reason. An honest gap can be judged, a missing
   line cannot.
3. **A result belongs to one commit.** After a fix, repeat the check and everything the fix can reach.

## Contents

- [The way from freeze to published](#the-way-from-freeze-to-published)
- [What is checked where](#what-is-checked-where)
- [Preparation](#preparation)
- [Short and full version](#short-and-full-version)
- [Stop criteria](#stop-criteria)
- [Checklists](#checklists)
- [Release day](#release-day)
- [After publication](#after-publication)
- [Keeping the record](#keeping-the-record)
- [Known traps](#known-traps)

## The way from freeze to published

| Step | What happens | Done when |
|---|---|---|
| 1. Freeze | No new features on the release branch, only fixes. Version name, version code and the "What's new" entry are set | The list of changes since the last release is written down |
| 2. Risk list | For every change: what could break for somebody who updates? Order the areas by that | Every change belongs to a checklist area or has a check of its own |
| 3. Automatic checks | Full unit tests, debug build, minified release build and the community integration test run in CI on the release head | All green on the same commit |
| 4. Device checks | Upgrade path first, then the changed areas, then the [short version](#short-and-full-version) of everything else | Every row of the record has a result |
| 5. Wall checks | What needs a real board or a simulated one | Done, or listed as not tested in the record and in the release notes where users should know |
| 6. Fix and repeat | One fix, one pull request, one repeated check | No open blocker or high finding |
| 7. Texts | Changelog, release notes, "What's new", README and store text match what ships, in every language | Read once from start to end against the app |
| 8. Release day | See [below](#release-day) | Every channel offers the new version |
| 9. After publication | See [below](#after-publication) | Three quiet days |

## What is checked where

| | Checks | Cannot tell you |
|---|---|---|
| **CI, on every pull request** | Unit tests of logic, databases, protocols and many screens; the debug build. For community changes also a real community server and the minified release build | Whether a finger can do it, whether it looks right, whether a board lights |
| **Scripts and reading** | Same texts and placeholders in every language, manifest and permission differences, licences, version numbers, size, links | Whether the text is true |
| **A phone without a board** | Upgrade and fresh install, every screen, keyboard and rotation, notifications, offline behaviour, background work, speed | Anything a controller answers |
| **A simulated board** | Connection, what is sent, reconnects, switching boards, errors | LED numbering of a real kit, range, power, real timing |
| **A real wall** | That the right holds light in the right colours, with other people and apps around | — |

A simulated board needs a second device: a phone does not see its own Bluetooth advertisement.

## Preparation

**Phones.** At least one with the lowest supported Android version or close to it, and one with a current
version. One without Google services, since the app promises to work there. Write down model, Android
version, language, font size and navigation mode (gestures or three buttons).

**Builds.** Three are useful:

| Build | For |
|---|---|
| The last release and the release head as **debug builds with the same application id and the same debug key** | The upgrade path. The id of a branch build comes from the branch name, so build both from one branch name |
| The release head, **minified** (`assembleRelease`) with that id and key | What only breaks in the release build: missing classes, serialisation, reflection |
| The published APK of the last release | Size, permissions and signature to compare with |

Never test on the app somebody uses every day. Its data belongs to a person, and a backup started there
replaces the person's real backup.

**Accounts.** Test accounts only, never a personal one. For the community two accounts, the second on
another phone or a script, so that somebody can write to you. Nothing that a test publishes may look like
real content; delete it afterwards.

**Test data**

- A long logbook made of real catalogue climbs: several boards, several angles, sends and attempts, some
  years old. The app offers *Settings → Back up & transfer* to export it once and import it for every run.
- An empty phone as the counterpart.
- One import file of each kind the app reads. If you share such a file, it must not contain anybody's data.
- A playlist, a favourite, a climb of your own, a training plan with a finished workout, a food diary day.

**Before every run** note the commit, the build, free storage and battery. Delete old logs of the phone.

## Short and full version

Times are for one phone and somebody who knows the app; waiting for downloads is not included. The
times of the lists U and F and of the S rows in list C were measured in the 0.2.6 run, the others are
estimates: correct them when you know better. A row marked **S** in the checklists belongs to the short version.

| | Contains | Time |
|---|---|---|
| **Short** | All rows marked S | about 3 hours, half of it for U |
| **Full** | Every row on one phone, the S rows on a second one | about 7 hours, better in two sessions |
| **Wall** | Checklists W and N | about 30 minutes per board type |

- A release with new features, a database change or a new library: **full**.
- A fix release: **short**, plus every row of the areas the fixes touch.
- After the last fix on the release branch: **short**, on the final commit.

**Never left out,** not even when their code did not change: the update from the last release (U1 to U5), from older
ones (U8) and inside the app (R7), the encrypted backup (D2) and *Share app → Share offline* (D3). They carry
everything a person has, and a new table or setting can break them from far away. If one of them was not done, the
verdict in the record says so.

## Stop criteria

| Severity | Means | Consequence |
|---|---|---|
| **Blocker** | Data is lost or wrong, the app does not start or update, a key or private data gets out, a wrong hold lights on a supported board | Stop testing, fix, start again with the upgrade path |
| **High** | A main path is broken without a way around it: connect, light, log, import, back up, read or send in the community | No release until it is fixed |
| **Medium** | A main path has a way around it, or a side path is broken | Fix if the fix is small and safe. Otherwise the record names it, and the release notes if users will notice |
| **Low** | Looks or wording | Write it down |

Also stop when the same build gives different results in the same check and nobody knows why.

## Checklists

Each row has an id for the record. "Risk" says why the row exists. Texts in *italics* are the English
labels of the app.

### U. Upgrade (55 minutes: 25 to enter the data, 30 to compare; about 10 more for each older release in U8)

The most important list: everybody who has the app takes this way. The catalogues of three boards take
about 25 minutes more to arrive; F7 fits into that time.

| Id | Steps | Expected | Risk |
|---|---|---|---|
| U1 **S** | Install the last release, finish the first steps, import the test data, light or log something, note the counts in *Logbook* and *Statistics*. Export the data | — | Starting point |
| U2 **S** | Install the new build over it, without uninstalling. Open the app | It starts on the same board. "What's new" shows once, for this version only | Database migration, version code |
| U3 **S** | Close "What's new" by its button. End the app, open it again | It does not show again | |
| U4 **S** | Export again **before you change anything** and compare both files entry by entry. Then compare the counts and open three old entries | Nothing missing, nothing changed that the changelog does not explain | Migration, changed counting rules |
| U5 **S** | Go through the settings pages | Every setting is as before, new ones have the documented default | Lost preferences |
| U6 | Playlists, favourites, notes, own climbs, training plan, food diary, body values | All there | Each has its own tables |
| U7 | Update while a download or an import runs; update with little free storage | The app starts, the work goes on or says what to do | Interrupted migration |
| U8 **S** | Update straight from older releases, at least the three before the last one, each with a logbook, lists, a draft and changed settings made in that release. The one with the most downloads first | As U2 to U5, with one combined or two short "What's new" windows as planned | Several migrations in a row; many people skip releases |
| U9 | An exported file written by the last release, imported into the new one | Same counts as in U1 | File format |

### F. Fresh install (20 minutes, 20 more while three catalogues load)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| F1 **S** | Install, open, go through the first steps with *Start fresh* | No "What's new". The chosen board opens with a list of climbs once its catalogue has arrived | New users see this first |
| F2 **S** | Deny every permission that is asked for | The app explains what is missing, and everything else works | Wrong assumptions about permissions |
| F3 | The first steps without a network | It says what is missing and carries on when the network is back | |
| F4 | *Restore a backup* in the first steps, with a test account. Then an exported file from another account | Same data as on the other phone. The file: a clear note about the other account, and the statistics match the file | |
| F5 | Each import offered in the first steps, with the test files | Counts match the file; a second import adds nothing twice | Duplicates |
| F6 | The first steps with the largest font and in every language | No text cut off, every button reachable | |
| F7 | While catalogues still load: open the climb editor, set holds and a name, *Save as draft*, tap again | The editor says that it waits; afterwards the draft is there once | A locked database, saved twice |
| F8 | The guided tour, step by step, with a board or a simulated one near | It starts when the catalogue is there, follows the marked control and can be skipped | A step that waits for something that never comes |

### A. Everywhere in the app (15 minutes)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| A1 **S** | Main menu: open every entry and come back | Only the features of this release are offered; Back never ends the app by surprise | A switched-off feature that is still reachable |
| A2 **S** | *Appearance & language*: every language, light and dark | No text in the wrong language, everything readable | |
| A3 **S** | A dialog with a text field while the keyboard is open, at least one per area | The cursor is at the end of the text, the buttons are above the keyboard | Easy to break, easy to miss |
| A4 | Turn the phone, and change the font size while a screen with input is open | Input stays, nothing overlaps | |
| A5 | Developer option "Don't keep activities", or end the process in the background, then come back | Same place, text still there, and everything drawn as after a normal start (for example the colours of the grades) | Lost state; values that only one page computes |
| A6 | Three-button navigation: sheets and lists down to the last row | The last row and every button are above the bar | |
| A7 | Screen reader on the board browser, a climb and the settings | Every control says what it does | |

### B. Board browser, climb page and logging (25 minutes)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| B1 **S** | Open the board browser, scroll 200 rows, change the angle, change the board and back | No stutter, no duplicate rows, the count fits the list | Large catalogues |
| B2 **S** | One filter of each kind, two combined, then reset | The count changes with each step, reset brings back the first count | Query changes |
| B3 **S** | Every sort order, in both directions, with and without a filter | The order is right at the start and at the end of the list, and the set of climbs stays the same | A sort that loses rows |
| B4 **S** | Status filter *Sent*, *Tried* and *New* at two angles | Matches the logbook for exactly this angle | Counting rules |
| B5 **S** | Open a climb, swipe through ten, log a try and a top, undo one | Each log lands on the climb and angle on screen; the marks in the list follow | Wrong angle or wrong climb |
| B6 | Hold search with one hold, three holds and an area | The count and the list fit | |
| B7 | Every supported board: catalogue loads, the picture and the holds fit, a climb opens | Holds sit on the picture; the brand's own colours are right | One brand broken by a change for another |
| B8 | Your own climb: create, edit, light, delete. Publish only with a test account | It appears where it should, and nowhere else | |
| B9 | *Board map*: my location, a gym, choose its board | Location is asked for only on a tap; the chosen board is set | |

### L. Logbook, statistics, playlists (20 minutes)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| L1 **S** | Logbook with the long test data: open, scroll, filter, open an entry, swipe on | Opens at the angle it was logged at | |
| L2 **S** | *Statistics* for every period and for one board | The numbers follow; one number is recounted by hand | Counting rules |
| L3 | Year in review: every page, share one, cancel | No name and no exact date unless switched on | Privacy |
| L4 | A playlist: create, order, start, light or skip, pause, finish | The summary matches what was logged | |
| L5 | Day recap: open and share, cancel | Matches the logbook | |

### C. Community (20 minutes, the S rows 11)

Two accounts. Say in a test room that you are testing.

| Id | Steps | Expected | Risk |
|---|---|---|---|
| C1 **S** | *Settings → Community*, join with a new test account | The rules come first; then the room list | |
| C2 **S** | Open a room, send, let the second account answer | On screen at once, a tick once the server has stored it, the answer appears live | |
| C3 **S** | Type, leave, come back; end the process, come back | The text is still there, the list marks the room | Lost text |
| C4 **S** | Block the network for the app, send, unblock | "Offline" at once, the message goes out by itself, once | Lost or double messages |
| C5 **S** | With the app closed: the second account mentions you | A notification within the time the release notes promise; a tap opens the message; Back stays in the community | Background limits, cold start |
| C6 | Threads, forum topics, reactions, edit, delete, report, hide a person. Edit two messages in a row, then delete one | As labelled; deleting says what stays on the server. Both edited messages say so, the deleted one no longer does | |
| C7 | Pictures and files: send, open, long press, one that is too large; a text file and a script | The picture leaves without its metadata; the limit is explained; a long press opens the message menu; only the script is marked as a program | Privacy |
| C8 | Search in a room and everywhere, with and without a network | Hits open the message; the screen says where the search runs | |
| C9 | A room's notification level, following a thread, muted | Exactly the promised notifications, no others | |
| C10 | Back up the community account, remove it from the phone, bring it back | Same account, same rooms | Lost account |
| C11 **S** | In a direct message between the test accounts: 4,000 times `>` and a word, a very long text, deeply nested lists. Open, search, look at the room list; delete it | Shown as plain text, nothing hangs, the app does not end | One member can close a room for everybody |

### T. Training and nutrition (25 minutes)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| T1 **S** | *Today*: the check-in, the suggestion, "Why?" | A worse check-in never makes the suggestion harder | Safety |
| T2 **S** | Run a workout: finish sets, change a weight, swap an exercise, save | The summary shows what was done; *Today* and the logbook agree | |
| T3 | Injury or pain: report, look at the suggestion, end it | The suggestion spares the body part; the text sends you to a professional where it should | Safety |
| T4 | Nutrition: search a food, scan a code, add a photo, a day without a network | The sums fit; nothing leaves the phone that the text does not mention | Privacy |
| T5 | Body values: add, correct, delete with undo; units metric and US | The chart and the list agree | |
| T6 | Each import into training and nutrition, twice | Nothing is there twice | |
| T7 | The coach's suggested projects, with the long test data. Work out the first six from the exported file | Climbs tried three times or more, and not sent at that angle or a steeper one | Counting rules |

### D. Data, backup and sharing (45 minutes)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| D1 **S** | Export, delete the logbook data, import | Same counts as before | Data loss |
| D2 **S** | Encrypted backup with a test account made for this run, best against servers of your own: back up, restore on a fresh install or another phone. Then restore a backup written by the last release | Same counts, lists, own climbs and training; without the key nothing can be restored; the message names what is missing when no server answers | Data loss |
| D3 **S** | *Share app → Share offline*, in both directions between the new release and the last one: the catalogues, and the app itself to a phone with the last release. Break the transfer off once, let the sender vanish once, then go on. Start one share with every catalogue loaded, on the phone with the least memory. Look into the shared file for a draft and a board name you made up | The other phone gets all of it, an update through sharing included, and goes on where it stopped. The app stays alive on the sender. The receiver's own logbook is as before. Keys, community data and your names for boards stay on your phone | Data loss, privacy, memory, two versions that do not understand each other |
| D4 | Each board account: connect, import, import again, disconnect | Nothing twice; disconnecting deletes the stored login | |
| D5 | *Delete local data*, one kind after the other | Exactly this kind is gone | |
| D6 | No network, a network without internet, a slow network | Clear messages, no endless spinner | Missing time limits |
| D7 | Each export format: compare the message with what is in the file | The message counts what the file has; it says where a full backup is | A partial export taken for a backup |

### W. At a wall (20 minutes per board type)

With a simulated board first. A real wall is the only proof for the colours and holds.

| Id | Steps | Expected | Risk |
|---|---|---|---|
| W1 **S** | Search, connect, light a climb you know by heart | Every hold of the picture lights in its colour, no other | Wrong mapping: a blocker |
| W2 **S** | Light five climbs by swiping, turn off | Only the last one is lit, then the wall is dark | |
| W3 | A climb with holds in all four corners, on the largest size you can reach | As W1 | Position numbers above 255 |
| W4 | Lock the phone for five minutes with a lit climb, come back; walk out of range and back | The app shows the real state and connects again | |
| W5 | A second phone, and another app, take the wall over and give it back | The app says who has the wall, and never claims a climb is lit when it is not | |
| W6 | A playlist at the wall, with rests | Every climb lights, logs land on the right one | |
| W7 | Two walls of one brand in range | Each can be told apart, the app connects to the chosen one | |
| W8 | What this release changes for boards, step by step from the changelog | As described there | |
| W9 **S** | Not on Quantum: light a climb, press the plus, light a second one from the list, then turn each off by its own lamp | From two on each climb has one colour, easy to tell apart from two metres, foot holds still visible. The rest stays lit when one goes off, the last one leaves the wall dark | New in 0.2.6, so far only on a simulated board |

### N. Names and remembered boards (10 minutes, 10 more with two boards)

Every board the app was connected to is remembered and can carry a name and a type (layout and size) of
your own. The app shows a type only where it knows one. One board or a simulated one is enough for N1 to N7.

| Id | Steps | Expected | Risk |
|---|---|---|---|
| N1 **S** | Connect from the climb list | No more taps and no slower than in the last release; the sheet closes by itself | The main path of every session |
| N2 **S** | Open the sheet, tap the pencil, enter a name, save. Light a climb | The sheet shows the name, the climb lights as before | The own name used where the Bluetooth name is needed |
| N3 | A name with emoji, a very long one, one written from right to left; the same with the largest font | At most 40 characters, no broken emoji, the pencil stays in reach | |
| N4 | Empty the name; forget the board; restart the app | The Bluetooth name is back; a forgotten board stays away until the next connect | |
| N5 | Disconnect, switch the board off, open the sheet, tap the board | It is listed under *Remembered boards*. After a little over 20 seconds "Connection failed" appears and stays while the app searches again | An attempt that ends without a word |
| N6 **S** | With the pencil, choose the type of the board. Disconnect, set another layout, connect | The sheet stays open and shows both layouts. *Switch* changes the list and stays connected, *Keep* stores the current one. Nothing changes before the tap, and the next connect does not ask | Wrong holds light after a silent switch |
| N7 | Change the layout while connected, connect again. Then connect from the editor, a playlist and PaintBox with another layout set | The app disconnects on the change and does not ask afterwards; in the other places there is no question and what is open stays | |
| N8 | Two boards with the same Bluetooth name: name both, tap one, then the other. Repeat after both were without power | The board you tapped lights, and both names are still on the right board | A controller that changes its address |
| N9 | Share the board with a second phone | The second phone never shows your name for it | Privacy |
| N10 **S** | Update from a release that remembered one board only | The board is still remembered | Stored settings of the old format |
| N11 | Connect a Tension, MoonBoard, Grasshopper, Decoy or So iLL board for the first time | The list shows the brand only, and there is no question about the type | A guess shown as a fact |
| N12 | Shiny Wall and Quantum, each with another model set in the app | Shiny Wall and the Belay Board show their type before connecting, the other Quantum models from the first connect on. The list marks them, the sheet warns; Quantum offers *Switch* only | Wrong holds light |

### R. The release itself (30 minutes, without a phone)

| Id | Steps | Expected | Risk |
|---|---|---|---|
| R1 **S** | Version name, version code, minimum Android version | Higher than the last release; the minimum as announced | Update impossible |
| R2 **S** | CI on the final commit | Green, not only on an earlier one | |
| R3 **S** | Minified build | Builds, and no missing classes are reported | Crash only in the release build |
| R4 **S** | Manifest of the last release against the new one: permissions, exported components, `debuggable`, backup rules | Every difference is wanted and is in the notes | Privacy, security |
| R5 | New or updated libraries | Licence listed, no Google services, no trackers | |
| R6 | Size of the APK against the last release | Every megabyte has a reason | |
| R7 **S** | The updater of the *last* release against the planned version. Best by a real update: a test build of the last release that asks an update source of your own. Then offer it an APK of another package | It finds, verifies and accepts it: same package, same signing certificate. Data and settings are unchanged after it. The foreign APK is refused | Nobody gets the update |
| R8 | Every new or changed text, in every language | Same meaning, same placeholders, no missing text | |
| R9 | Changelog, release notes, "What's new", README, store text, security and privacy text against the app | No promise the app does not keep, nothing important left out | |
| R10 | Flaky tests since the last release | Cause known or fixed; a flaky test can stop the release run | |

## Release day

1. The record is complete, and no blocker or high finding is open.
2. The release date stands in `CHANGELOG.md` and in the first line of `RELEASE_NOTES.md`. The release
   workflow refuses to run while one of them says "TBD" or "Unreleased".
3. The final commit is green, and the short version ran on it.
4. The project owner merges to `main`, starts the release and approves it. Nobody else can.
5. Do not merge anything to `main` until the run has ended: a later step reads from there.
6. The run signs, publishes and then checks every channel. If a channel lags behind, start the same version
   again; the run repairs what is missing and does not build a second APK.
7. Look with your own eyes: the release page, the store and the website name the new version.

## After publication

| When | What |
|---|---|
| Within the hour | On a phone with the *last* release from the download page: *Settings → App updates* finds the new version, verifies and installs it. Data is still there, "What's new" shows once |
| Within the hour | The same through the app store, on a phone that got the app there |
| Same day | A fresh install from the download page; the checksum matches the file next to it |
| Three days | Read bug reports, community rooms and issues once a day. Data loss, a crash at the start or wrong holds: prepare a fix release at once |
| After three days | Close the record: what came back from users, what the next run has to check |

An update cannot be taken back: Android does not install an older version over a newer one. The way out of
a bad release is always a newer one.

## Keeping the record

- One row per check: id, what was done, on which commit, result, evidence, time. Results are `PASS`,
  `FAIL`, `FIXED` (with the pull request), `BLOCKED` and `NOT RUN`, the last two with the reason.
- A check repeated after a fix gets a new row. The old row stays.
- `PASS` only for what you saw yourself. "The unit test covers it" is a row for the unit test, not for the phone.
- Evidence is a screenshot, a log line or a number. Screenshots show no people, no names and no personal data.
- The record is public. It names phone model and Android version, but no serial numbers, addresses,
  accounts, servers or people.
- Findings get a severity, steps to repeat them and the pull request that fixes them.

## Known traps

- **Different application ids never test an upgrade.** Two branch builds are two apps next to each other.
- **A debug build is not the release.** Only the minified build shows missing classes, and only it is as
  fast as the real app. Measure speed there, after the app has been opened a few times.
- **The phone's own switches change more than you want.** Airplane mode ends Bluetooth, too. Block the
  network for the app alone where you can, and undo it afterwards.
  With adb, for one app: `cmd connectivity set-chain3-enabled true`, then
  `cmd connectivity set-package-networking-enabled false <package>`. Set both back at the end.
- **Swiping the app away is not the same as Android ending it.** Some phones block background work after
  a swipe, and so does a forced stop, which also removes the app's notifications. For "Android ended the
  app", leave the app and use `am kill <package>`.
- **A build installed over adb is slow at first.** It is not precompiled and takes about twice as long. Before
  you measure: `cmd package compile -m speed-profile -f <package>`, then start the app again.
- **Screen dumps lie about time.** `uiautomator dump` waits for animations. Measure with screenshots taken on
  the phone.
- **Background work may come late.** Android delays it in the pocket and when the battery is low. Note
  the waiting time, do not just tick "arrived".
- **Tapping fixed coordinates goes wrong** when a list moves. Look first, then tap.
- **Different climbs share a name.** Compare lists by id or setter, not by name. A logged climb that the
  catalogue has marked as deleted is missing in the board browser; that is right.
- **Catalogues change every day.** A count from yesterday can differ today. Compare on the same phone,
  shortly one after the other.
- **A green run can belong to an older commit.** Compare the commit, not the colour.
- **Red is not always a bug.** A failed download in CI says so in its log. Repeat it once; if a test fails
  twice, it is a finding.
- **Empty is not passed.** A list without entries, a search without hits or a test that was skipped proves
  nothing.
