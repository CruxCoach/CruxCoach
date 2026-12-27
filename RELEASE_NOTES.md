# CruxCoach 0.2.6 — 2026-12-01

A fix release for 0.2.5. It also makes logs at different angles count the way the board makers' apps
count them.

## Changes
- **Per angle.** Tried and sent now count per climb and angle. A climb you sent at 40° is no longer
  "sent" at 25° in the board browser's filter, the playlist generator and the statistics. The Try and
  Top buttons show the angle on screen and all angles, for example "Try (0 · 3)". MoonBoard is
  unchanged.
- **Your logs in the list.** The board browser marks the climbs you sent or tried at the angle you set,
  and shows the angles of climbs you sent only at other angles. A climb's page lists the other angles you
  logged it at, and its angle picker marks them.
- **Waistline food diary.** The Waistline import now brings your food diary too: from the database
  backup every food with its meal, amount and nutrition, and from the diary CSV the day totals. Find it
  under Nutrition → ⋮ and in the training settings.
- **All body readings.** "All entries" on the body page lists every reading by month, to correct or
  delete.
- **Quantum: one route follows you.** The lamp lights your climb and turns it off again. Lighting
  another climb replaces it, and swiping to the next climb takes the lit route along. Another route on
  the wall is named at the top of the page; a tap lists them, with "Clear wall" for one somebody left
  behind. Disconnecting turns your route off. START and TOP are written at the holds.
- **Connect and light in one tap.** "Connect" on a climb's page lights the climb once the board is
  connected.
- **Sort by grade or name** in the board browser.
- **Quantum: start and finish holds in colour.** Start holds light white and finish holds red on the
  board when only your climb is lit, as in the board's own app, which lights starts green. White
  stands out against the green of the first layer and matches the climb picture. Experimental, not
  yet tried on a real board.
- **Strength comparison from published data.** Finger strength and weighted pull-ups are compared with
  data from Power Company Climbing and Lattice Training, for men and women separately. Instead of one
  "typical" grade the app shows the range of grades where a value is common, and how much strength
  explains: finger strength about half of the differences in grade, pull-up strength about a third.

## Fixes
- **Shiny Wall routes light in the right colors.** 0.2.5 sent the wrong role codes, so a real
  wall showed starts as hands, hands as tops, and no feet or tops.
- **Shiny Wall pictures in Shiny Wall's colours.** Start red, hand cyan, foot magenta, top yellow,
  as in Shiny Wall's own app.
- **Quantum: the next climb replaces your previous one.** If they share holds, Light now swaps
  your own previous climb out instead of refusing.
- **Quantum picture colours.** Start white, hand blue, top red, foot orange: none of them is a layer
  colour, so a climb's start no longer looks like layer 3. A thin dark edge keeps every hold ring
  visible on light board pictures.
- **The banner stays with its board.** After switching boards, it no longer shows the climb you lit
  on the other board as still visible.
- Shiny Wall shows its angles right after you switch boards; before, they appeared only after a
  restart, and an angle above 60° left the list empty.
- Swiping from the logbook opens each climb at the angle it was logged at.
- Offline sharing brings Shiny Wall along also when it updates the app, and the receiver keeps the gym
  locations of every board.
- The Shiny Wall account import waits for the catalogue instead of skipping entries.
- Waistline 3.11.1 writes only today's row into its CSV (a Waistline bug); the import says so and
  points to the database backup, which has every day.

## Compatibility
CruxCoach 0.2.6 requires Android 9 or newer, like 0.2.5, and works without Google services. It updates
0.2.5 in place, and backups from 0.2.5 restore in 0.2.6.
