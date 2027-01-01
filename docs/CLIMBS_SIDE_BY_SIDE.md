# Climbs side by side

Several climbs lit at once on boards that show one picture: Kilter, Tension,
Grasshopper, Decoy, So iLL, Touchstone, MoonBoard and Shiny Wall. Quantum keeps
its own layers in the controller ([QUANTUM_MULTI_CLIMB.md](QUANTUM_MULTI_CLIMB.md)).

> Tried with a simulated board. How well the colours can be told apart on real
> holds is not known yet.

## Rules

- **Two climbs fit when no LED belongs to both.** On a MoonBoard that lights the
  LED above *and* below a hold, neighbouring holds can share an LED, so LEDs are
  compared, not holds.
- Same board, layout, size and angle, and an LED for every hold of the climb that joins. Routes with
  several frames stay alone; while climbs are lit side by side a route plays on the screen only.
- **One climb looks as it always did**, in its role colours. From two on each has
  one colour, on the wall and in the app, and only its start and top stand out (see
  Colours). Back to one, the role colours return.
- **The picture shows what the wall shows.** A start or top of any lit climb has the
  ring colour it has on the wall, with a thin ring in the climb's own colour inside, so
  it stays clear whose it is. START and TOP are written at the holds of the climb on
  the page.
- **Without the plus** the next climb replaces the one that is lit, sent by itself or
  by the lamp as set. New is only that the lamp of the lit climb turns it off, and
  the row with the dot and the plus above the three buttons. The buttons keep their
  places and widths whether the row is there or not.
- With the plus on, or several climbs lit, nothing is sent by itself: opening a
  climb, swiping and logging leave the wall alone.
- **Several lit, plus off:** the lamp says "Swap" with the colour that changes hands, and
  the climb that goes off is faded in the picture. It is the one picked in the
  overview, else the one lit last; after one was turned off, the first.
- A climb that does not fit is shown before the press: the lamp says so and the
  taken holds have a ring. Nothing is sent and nothing waits.
- The lamp of a lit climb turns that one off. The others are sent again without it,
  and the plus goes on: the free place is for the next climb, nobody else's is taken.
- **With the plus on, or several climbs lit, the list and a swipe on the climb page go only
  to climbs the lamp would light**: beside all lit ones with the plus, else beside the ones
  that stay. The chip "Fits beside" above the list takes that away for both. It then stays
  away until the plus is pressed again or the wall goes dark.
- The climbs on the list that do not fit go at once, before the search that fills it up is
  done: otherwise one of them is tapped. Without the chip the list from before is back at once.
- A swipe keeps the page on screen and the order of the list. It goes on through what
  the list has found beside the lit climbs, since few of the list a page was opened from
  may fit. Climbs reached that way open at the wall's angle. Playlists keep their climbs.
- The plus ends a search that found the lit climb, and sets the list to the angle of the
  wall, again when the wall is tilted.

## Colours

| Controller | Order | Start and top, of every climb | Foot holds |
|---|---|---|---|
| Aurora, API 3 | cyan, magenta, yellow, green | white and red, as on a Quantum board | same hue, darker |
| Aurora, API 2 | cyan, magenta | white and red | same colour (a darker one would go out) |
| MoonBoard | blue, red: the box only knows its three role colours | both green | none |
| Shiny Wall | cyan, magenta, yellow: the fixed colours of hand, foot and top | both in the colour of a start | same colour |

Where start and top share a colour the upper one is the top.

## How many

By the width of the wall: from 180 inches four, from 130 inches three, otherwise
two. MoonBoards and API-2 boxes two. The share of the catalogue that still fits
beside climbs drawn from the 300 most popular ones at the most popular angle:

| Board | beside 1 | beside 2 | beside 3 | most |
|---|---|---|---|---|
| Kilter 16 x 12 | 60 % | 36 % | 23 % | 4 |
| Kilter 12 x 12, 12 x 14 | 59–62 % | 36–40 % | 22–26 % | 3 |
| Tension 2, 12 wide | 54–66 % | 32–45 % | 20–31 % | 3 |
| Decoy 12 x 12, GrandMaster, Touchstone | 56–60 % | 32–39 % | 20–26 % | 3 |
| So iLL 12 x 12 | 45 % | 23 % | 12 % | 3 |
| Kilter 8 x 12 and 7 x 10, Homewall | 43–51 % | 22–28 % | 12–16 % | 2 |
| Tension 1, Tension 2 8 wide | 38–61 % | 16–38 % | 7–25 % | 2 |
| MoonBoard, one LED per hold | 45–54 % | 21–29 % | 10–16 % | 2 |
| MoonBoard, two LEDs per hold | 24–29 % | 5–9 % | 1–2 % | 2 |

Shiny Wall was not measured: two on 12 columns, three on 18.

## What counts as lit

`BoardBleConnection.wallClimbs` lists only what this phone wrote in full. It is
set and cleared under the lock of the write itself. Every other writer ends it: a
relay guest (also a guest who turns the board off), a playlist, the editor, a
picture, a game, a clear. So do a failed write and a disconnect. Several
climbs never come back by themselves. After a guest or after the lamp turned the
wall off, neither does a single one. Otherwise a new colour in the settings sends
the last single climb again, as it always did.

- A board that takes several connections can be written by another phone without
  this one noticing. There the lamp sends a single climb again, as before; the
  overview behind the dots turns it off.
- A guest on somebody else's relay has no plus: this phone would not learn what
  the host sends.
- A session that owns the board has no plus either.

`WallClimbPolicy` holds the rules without Android, `WallClimbPages` decides what a
climb page offers, and the list filter asks the same function as the lamp.
