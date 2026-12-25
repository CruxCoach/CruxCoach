# Board layers and Quantum multi-climb

> **Experimental.** Quantum support is not yet tested on a real Quantum board.
> The app marks it experimental where a board is picked or connected. A lit
> route may not show as confirmed (see "Projection" below).

## Product contract

CruxCoach models simultaneous board projections as **board layers**, not as a
Quantum-only UI trick. `BoardBrand.maxSimultaneousClimbs` and
`supportsIndependentClimbLayers` are the capability boundary. Quantum is the
first adapter with four independent layers; every existing board remains at
one layer and keeps its existing wire format and send semantics. Several climbs
on those boards are one picture sent by this phone, not layers of the
controller: see [CLIMBS_SIDE_BY_SIDE.md](CLIMBS_SIDE_BY_SIDE.md).

The rack has four local staging slots. Assigning the current climb only changes
the preview; it performs no BLE write. Each slot has its own lamp button and a
separate **send all** lamp transmits every staged slot sequentially. For Quantum,
opening, swiping or reconnecting on a detail page never claims a place on the
wall; the retained wall always starts at an explicit lamp action. Swiping on
from a climb this phone has lit moves that route (see "One climber, one
route"). Other board families keep their pre-0.2.2 automatic/explicit
detail-send preference unchanged.

Removing an unsent preview is local-only. Removing a physically active layer
always sends `TURN_OFF_USER` for that installation-owned UUID, also when the
route list does not name it: a played route can be lit without being listed.
Removal is done when the route list read afterwards does not name the UUID,
even if the controller refused the command: an identity without a route (a
PaintBox picture past its play time) has nothing to turn off. Without a list
(the link is then retired), it is done when the write is acknowledged and not
refused; if it did not take effect, the route stays lit until the controller's
auto-off time. Normal switching never sends
`TURN_OFF_ALL` and therefore cannot erase another climber's projection. `TURN_OFF_ALL` remains confined to the separate, explicitly
named clear-entire-wall API, whose global effect is intentionally not a rack
management operation; since 0.2.6 the rack sheet offers it as "Clear the
wall…" behind a confirmation. Generic clear and Kilter animation cleanup refuse to run
on Quantum; every animation frame and its final clear are also fenced to the
board brand on which the animation began.

## One climber, one route

Most climbers light one climb at a time. Since 0.2.6 that is what the climb
page and the playlist player do by default; the four layers are for a climber
who deliberately puts several routes on the wall.

- **The lamp replaces.** While this phone has exactly one climb on the board
  and no other layer, lighting another climb takes its place under the same
  identity and colour (`QuantumLayerUiPolicy.soleOwnLiveSlot`), as on every
  single-projection board and with eWalls' Play. A second route of the same
  phone is a deliberate choice: the plus (see "Colour instead of layers").
  With several routes of this phone lit, the lamp replaces the one chosen in
  the wall overview, by default the first.
- **The lamp turns off.** On the page of a climb that is this phone's confirmed
  route on a live roster (`litLayerFor`), the lamp is drawn in the route's
  colour and sends `TURN_OFF_USER` for that identity, without a question. The
  rack's remove buttons keep their confirmation.
- **The wall follows the swipe.** Swiping to the next page, and Next/Previous
  in a playlist, while the page being left is this phone's lit route sends the
  new climb to the same layer once the page has rested for 600 ms
  (`followSlotAfterLeaving`). A swipe never claims a place: with nothing of
  this phone lit, or after the lamp turned the route off, it sends nothing;
  neither does opening a page or reconnecting. The swipe takes the route
  along only while exactly one route of this phone is lit; with the plus
  armed, or after a jump from the wall overview, nothing moves. A climb that
  cannot be lit (a hold shared with another route, more than 92 diodes)
  leaves the lit route as it is, and the next swipe still follows. This
  holds under both send-mode preferences: the preference is about claiming a
  wall, and the climber did that with the lamp.
- **The wall is named in dots, not in a rack.** While the route list is read
  live, the page's title row carries one dot per lit route in its wall
  colour: this phone's first, then other climbers'; a route that is not in
  the catalogue shows "?". Where the title row is too narrow, the dots fold
  into one with a segment per route. Up there they cover no hold of any
  board picture and the page does not move when they come and go. A tap
  opens the wall overview: every route with its colour and remaining time; a
  row opens the climb, and a row of this phone unfolds its other colours,
  "restart the play time" and off. "Clear wall" is there too. See "Colour
  instead of layers" for the rules. The playlist player shows no dots; its
  picture opens the climb's page.
- **Leaving takes the route along.** The climber's own Disconnect in the
  connection sheet first turns off every climb this phone has lit
  (`turnOffOwnQuantumClimbs`), as eWalls does, and the sheet says so before
  the tap. A PaintBox picture stays, and so does everything when the link
  drops by itself or the idle timer disconnects.
- **Clearing the wall.** The rack sheet offers "Turn off my routes"
  (`TURN_OFF_USER` per identity) and, while another climber's route is on the
  wall, "Clear the wall…": `TURN_OFF_ALL` through
  `clearQuantumBoardExplicitly`, after a dialog that says how many routes of
  others go off. It is for a route somebody left behind, which otherwise
  blocks its holds for the controller's whole play time. The same action is
  offered under a refusal such a route causes.
- **Words at the holds.** The board picture writes START and TOP at the start
  and finish holds of the climb on the page. The wall shows a route in one
  colour as soon as a second one is lit; the picture still tells them apart.

All of it is covered by tests against fakes and by BoardSimulator, not by a
real board.

## Colour instead of layers

On the climb page a Quantum wall is not four numbered layers. A colour means
"lit", and the lamp is the only control that changes the wall
(`QuantumWallColourPolicy`, pure; the view model acts on its decisions). It
applies while the route list is read live; otherwise the dots show the last
known wall and the lamp is the ordinary one.

- **The lamp shows the colour before the press.** It is the colour of this
  phone's lit route, whose place the climb takes, or, with the plus armed,
  the next colour nobody uses. On the page of this phone's lit climb the lamp
  turns it off; a climb another climber has lit shows "Lit" and has no
  button.
- **The plus adds a route.** It is offered next to a route this phone has
  lit, while a layer, a place on the wall and a colour are left
  (`roomForNewColour`). Armed, it shows the colour it has ready as a dashed
  dot, and the next lamp lights next to the lit routes. It ends by itself
  when the wall has no room any more.
- **The lamp never refuses.** When a lit route holds a hold the climb needs,
  or the wall has four routes, the lamp shows a clock and, where the times
  are known, how long it takes. A press lets the climb wait. One climb waits
  at a time.
- **A waiting climb lights by itself.** It belongs to the connection, not to
  a page (`QuantumWaitingClimbs`): the climber may go back to the list or
  open another climb, and every open page shows the same wait. Whenever the
  route list (read every 10 s) changes, it is checked whether its holds and a
  place are free, and then it is sent.
  It keeps the colour the lamp showed: other climbs take that colour only
  when no other is free. It takes the place of the route it was pressed
  against; when that route is gone, or another climb was lit there meanwhile,
  it takes a place of its own (`waitingPlan`).
- **What ends the wait.** The climb lit, on this phone or on somebody
  else's; the lamp was pressed again ("stop waiting", which also stops a send
  that is on its way); the connection ended; a session took the wall over;
  the PaintBox editor was opened (at once; a send that is on its way is
  stopped); 30 minutes have passed, also when the phone slept through them,
  so that a climb nobody thinks of any more does not light up on somebody
  else. While a
  climb waits, the connection is held (`BoardConnectionOwner.WAITING_CLIMB`),
  so the idle timer does not end it; a session that needs the controller
  gets it all the same (`hasOwnersASessionMustNotInterrupt`).
- **Refused and lost sends** (`afterFailure`). A refusal by the checks or
  the controller (a hold, the place or the colour is taken) makes the climb
  wait until the route list has changed, and it is tried again every 30 s:
  what is in the way may be something the list does not show. A waiting
  climb's send that got lost (no answer, the route list changed under it) is
  repeated after 5 s, three times at most; then the wait ends, and the page
  of that climb, when it is open, shows the error. A waiting climb is sent
  with no page behind it. There is no send line, so the controller keeps its
  error (`BoardSendController.offPageLightError`); the entry in the history
  of sent climbs is written by the wait; and whether the climb belongs on
  the connected wall is asked at the press instead
  (`whenQuantumClimbFitsWall`).
- **A command of the climber goes first.** Taking the lit route along with a
  swipe, restarting the time, switching off and clearing the wall end a
  waiting climb's send; it is tried again shortly after. While a page or the
  private playlist sends, the waiting climb holds back; a plan of the
  playlist that is not on the wall yet gets 10 s for it, then it counts as
  left behind and is taken away. The lamp of another
  climb and a change of colour do nothing for the second or two such a send
  takes.
- **Remaining times.** The controller's value counts only once it was seen
  to fall. Until then this phone runs its own clock from the moment the
  controller accepted the route, and other climbers' routes show no time.
  Lighting a second route paints the first one again, which starts its play
  time anew; the app's clock follows.
- **Unknown routes.** Whether a route whose holds are not known blocks
  another one is `BoardLayerConflictPolicy.UNKNOWN_OTHER_ROUTE_BLOCKS`. It is
  off: the climb is sent next to it, and a refusal by the controller makes it
  wait. The sections below describe the conservative rule that applies when
  it is on.

## Identity and colour

The app creates one random installation UUID and derives four stable UUIDv4-shaped
slot identities from it with SHA-256. The seed is stored in app-private SharedPreferences.
It is deliberately unrelated to a CruxCoach/Nostr/vendor account and is never
sent anywhere except the locally connected board. Stable identities let a
restarted app recognise and remove its own retained controller entries.
The protocol's all-zero anonymous user sentinel is never accepted as a layer
identity or removal target because it is not installation-owned and may be
shared by another client.

The selectable palette is exactly the four unique controller colours produced
by eWalls 2.0.14 after its UI colours are normalized for BLE: green `#00ff00`,
cyan `#00ffff`, magenta `#ff00ff` and yellow `#ffff00`. (Its six visual swatches
collapse to these four protocol colours.) Colours already reported by the
controller—including other apps' users—are unavailable. Protocol RGB is always
the low 24 bits; Compose keeps the ordinary ARGB representation.

## Controller truth and failure handling

Quantum setup is ordered as one GATT transaction: service discovery and MTU
negotiation finish first, the 41-byte `fff5` controller record must identify a
known type (its rows and columns are logged when they differ from the
model's product data, never a reason to refuse the link), local `fff1`
notification routing must enable, and the `fff1` CCCD write must complete
successfully before the connection becomes writable. CruxCoach then queries
controller state with `REQUEST_USER_ROUTE_LIST` and reads the resulting state
at `fff4`. A bare `fff4` read is not current-state evidence: it is a cached
response and can therefore still describe the state before another client
changed the wall.
While the direct Quantum link remains connected the explicit query/read round
trip therefore repeats every ten seconds, so eWalls and other clients' routes
replace the local rack from controller truth. Every mutation likewise resets
notification recovery and requires an explicit `REQUEST_USER_ROUTE_LIST` round
trip under the BLE write lock. A
BoardSimulator's eWalls-compatible Quantum endpoint accepts that request and
exposes the resulting complete `0x47` snapshot through a fresh `fff4` read.
CruxCoach therefore reads `fff4` directly after the serialized request;
notification delivery remains a low-latency compatibility path, never the sole
source of truth. This behavior has not yet been validated against physical
Quantum hardware.
Only the requested `0x47` shape advances the explicit route-list generation.

The first query starts immediately after GATT setup and the explicit query/read
round trip repeats every ten seconds while connected. A complete snapshot is
labelled live; before the first snapshot the UI says it is reading board state.
If the link drops, the reconciled rack remains visible only as the last known
state. Returning the app to the foreground triggers an immediate refresh when
the last snapshot is ten seconds old (or no live snapshot exists).

`fff1` notifications are decoded with device address, minimum payload length
and maximum-player checks. A notification that holds a complete frame is one
answer, also when it carries bytes after the frame (a CRC or padding); only an
incomplete one is reassembled with the next callbacks. Unlike fff2 commands, the
eWalls 2.0.14 fff1/fff4 broadcast contract carries no CRC. Responses to
`ACTIVATE_WALL`, `BOARD_SWIPE` and `REQUEST_USER_ROUTE_LIST` carry zero to four
37-byte player records (route UUID, user UUID, remaining seconds, RGB).
Controller exception codes 5–11 and 254 map to distinct UI errors. Delta
acknowledgements advance the event revision but never satisfy a fresh,
authoritative-read precondition. The reserved fourth header byte must be zero;
it also keeps an echo of the route-list request from reading as an empty board.
A frame recovered across notification callbacks is trusted only inside the
freshly reset explicit-request generation; a timed-out read/request retires the
uncorrelatable GATT so its late callback cannot confirm a later operation.

### Projection

A climb is played as the controller's ordinary player route:

1. `REQUEST_USER_ROUTE_LIST`, and the write is refused unless every player is
   unchanged since the caller's capacity, colour and overlap preflight
2. one `BOARD_SWIPE(route, ownSlotUuid, colour, minutes, diodes)` for at most 92
   diodes, sent as one GATT write-with-response after MTU negotiation. `minutes`
   is the controller's auto-off time from `fff5` (bytes 39–40, seconds, rounded
   up to whole minutes), or 31 when it names none. No `TURN_OFF_USER` comes
   first: a new route for the same user takes the place of the old one.
3. the controller's answer to it, before anything else is sent: `fff4` is read
   every 250 ms until it changes, for up to 1 s, and `fff1` notifications count
   too. An exception for `BOARD_SWIPE` fails the send with its own message
   (colour or hold taken, board full, …); silence is no refusal.
4. `REQUEST_USER_ROUTE_LIST` again, as information only. Its answer is read from
   `fff4` every 250 ms for up to 3 s. A list that does not come does not fail
   the send; as for every route list request, the link is then retired so a late
   answer cannot confirm a later request. A `BOARD_SWIPE` refusal notified while
   the list is read still fails the send.

The send succeeds when the write is acknowledged and the controller reports no
exception. If the list names the exact route/user/colour tuple, the rack shows
the layer as confirmed. If it does not, the rack shows "sent; the board does not
list it" and keeps the layer, its holds and its place until its play time is
over, so it can still be removed and still blocks overlapping projections.
`ACTIVATE_WALL` with the open-ended 65535 duration is not used for playing: it
is the controller's route-building path, and the real XL left `ACTIVATE_WALL`
routes out of its route list.

PaintBox sends one such route per colour under its own four identities. Before
a new picture, and before a climb replaces a picture, it turns off every PaintBox
identity the controller lists or this phone lit on that board (in memory; a
colour counts as lit from the moment its write starts).

Every climb hold must resolve to a diode before the first Quantum command.
Unlike route/user/colour, diode membership is absent from controller readback;
silently dropping one unmapped hold could otherwise produce a partial wall
while the app reports the route as confirmed. Other board families retain their
existing partial-map warning behavior.

The diode plan also carries the physical controller identity and the Quantum
model proven from `fff5`, rather than trusting the configured preference. Both
detail and playlist capture that binding before loading geometry, revalidate
after disk/controller refresh, and the transport checks both fields again under
its write mutex. A disconnect/reconnect to another Quantum controller therefore
cannot receive the previous board's plan even when both controller snapshots
happen to be empty.

The encoder can split a route across several 92-diode frames, but whether a
second frame for the same route adds to the first or replaces it is not known
from a real board. Routes above that bound are therefore refused.

A write that times out, or a refusal, becomes `FAILED`; it is never presented
as sent. A send whose route list does not come afterwards counts as sent (the
link is retired, see above). The separate clear-entire-wall action likewise requires controller
readback (an authoritative empty snapshot); successful BLE transport alone no
longer clears local truth optimistically.

Every staged plan also has a process-local compare-and-set token. Detail and
playlist operations capture it before they suspend for catalogue reads or BLE.
Their later send, fail, confirm, or remove completion is ignored if another
surface has replaced that numbered slot, so an old operation cannot confirm or
delete the newer plan. Connection callbacks are similarly fenced to the exact
GATT attempt; a delayed disconnect from an older retry may close only that
retired object and cannot cancel setup for the current attempt. Exceptions
thrown by vendor GATT setup calls take the ordinary failed/disconnected path.

### Start and finish holds (single mode)

Since 0.2.6 a climb that is alone on the board shows its start holds white
and its finish holds red. eWalls 2.6.5 does the same with green starts.

Evidence. A capture of eWalls 2.6.5 against BoardSimulator (29 Nov 2026,
Quantum XL, route "Vector 1") shows the sequence: `BOARD_SWIPE` with all 12
diodes in the player colour, then `016500ff0003e80407da0bc43cc0`
(`0x65` SET_START_HOLDS: RGB `00ff00`, speed 1000, diodes `07da` `0bc4`) and
`0167ff000003e80217f3217f` (`0x67` SET_FINISH_HOLDS: `ff0000`, diode `17f3`);
stopping sent `TURN_OFF_USER`. Static analysis of 2.6.5 (`setHoldTypeHolds`)
gives the layout `01`, command, RGB, speed u16 BE, 2N, diodes u16 BE,
big-endian CRC: 10+2N bytes, chunked at 92 diodes, with no route or user, so a
hold-type frame applies to the whole board. eWalls sends them only in its single
mode, when the roster names no other player, and repaints its own route in one
colour once the roster shows another user. `0x66` (middle holds) is declared
but sent by neither app. No answer to `0x65`–`0x67` is known; CruxCoach awaits
none, and the parser reads only a refusal (`0xe5`, `0xe7`) of them.

Colours. CruxCoach sends the start holds in white `ffffff`, not in eWalls'
green `00ff00`: the first layer's default colour is green, so green starts
would not stand out on the most common lamp, and the Quantum climb picture
shows starts white and finishes red. The finish holds stay red `ff0000`, as in
eWalls. The frame layout is unchanged; only the RGB bytes of `0x65` differ from
the capture.

Rule. After a lamp's `BOARD_SWIPE` is acknowledged and not refused,
CruxCoach sends `0x65` with the climb's start-role diodes in white and then
`0x67` with its finish-role diodes in red (role classes as on the board
picture; an empty type is left out) only when all of these hold:

- the route list read after the play names exactly one player, and it is this
  route, identity and colour;
- the rack knows of nothing else lit: no other own layer (also none the board
  accepted without listing), no other app's route and no PaintBox colour;
- the lamp lights one layer (send-all with several layers sends none).

Detail and playlist lamps share this step in `BoardBleConnection.sendClimb`.
A failed hold-type write does not fail the send: the route is lit already.

Leaving single mode. The marked route is remembered per physical board and
kept on disk (`QuantumMarkedRouteStore`), because the board keeps a route lit
for its play time while Android may stop the app:

- Before a route of another identity is played on that board while the
  precondition list still names the marked route, the marked route is first
  repainted with its own play frame (same route, identity, colour and diodes;
  this restarts its play time). Its answer is read, the route list is read
  again and must still match the caller's preflight, and only then is the new
  route sent. A refused repaint fails the new route.
- When a route list read by the refresh shows another player next to the
  marked route, the route is repainted once in the same way.
- The same identity's next route, removing the marked identity with
  `TURN_OFF_USER` and the explicit `TURN_OFF_ALL` send nothing extra. A list
  that no longer names the marked route forgets it; it is never lit again.

Every repaint goes through the existing physical-board/model fence and the
owned-identity check, so it cannot reach another board or another user.

Assumptions (BoardSimulator's model, not hardware evidence): hold types
belong to the route painted just before them; a fresh paint of that route, the
same user's next route, `TURN_OFF_USER`, `TURN_OFF_ALL` and a black
`BOARD_SWIPE` clear them; another app's route leaves them, except on the diodes
it paints. Not known from a real board: whether it answers the hold-type
commands, whether `TURN_OFF_USER` clears them, and the timing between the
frames.

After an app restart the stored record is read again. The first route list
decides: a list that still names the route keeps it marked, so a second route
repaints it as above; a list that does not name it forgets it without a write.

The board picture follows the same record. While a confirmed layer's route is
the marked one, its start holds are drawn white and its finish holds red on
the climb's page and in the playlist player; after a repaint, and for every
other layer, all holds are in the layer colour, as on the wall.

## Catalogue identity and offline migration

Quantum's app climb UUID is not the controller route UUID. The local catalogue
therefore stores an authoritative `(app UUID, route UUID, model)` bridge plus
route metadata. Reverse lookup hydrates a foreign controller route to its known
climb name and hold set; known holds participate in overlap checks. Missing,
blank, malformed, wrong-model, or otherwise unresolved geometry remains
unknown and blocks another projection conservatively.

Foreign-player hydration requires the imported official route bridge. A direct
UUID match is allowed only for one of this installation's four controller user
identities, because community climb UUIDs are publisher-chosen and are not a
wire binding to an unrelated eWalls user. Thus a community UUID collision can
never make unknown foreign geometry appear safe.

Local share keeps two permanent compatibility views. A v1 receiver receives
the same Quantum-free legacy logical artifact at `/board.db.gz`; it never sees
Quantum geometry, bridge rows, or route metadata. A v2 receiver prefers the
full `/v2/board.db.gz` artifact and falls back to v1 only when the v2 endpoint
is genuinely absent, never after a corrupt or mismatched v2 response. Generic
catalogue rows, geometry that exists in the peer schema, route references, and
metadata validate before writing and commit in one SQLite transaction. A
mapping conflict or malformed official Quantum row leaves no partial generic
rows behind.

Pre-0.2.2 modern databases are also accepted. Additive geometry tables may be
missing, and geometry without a `board_brand` column is interpreted as Kilter;
present tables still have their required columns probed before any write.
Backup format 3 already carries the additive brand/layout fields used by
Quantum ascents, bids, own climbs, and own-climb stats. The 0.2.2 own-climb
visibility field is additive and defaults to listed when absent, while current
backups preserve hidden climbs. Public catalogue-only copies are not exported
as private own-climb lifecycle rows; a same-owner private restore can safely
promote that catalogue-first row without overwriting its public content. Thus
0.2.1 restores and current round trips require no format bump.

## Conflict and overlay UX

The compact strip presents one coherent four-place wall. Controller entries
using one of CruxCoach's four palette colours occupy that colour's numbered
visual place even when another app owns the player; such a place is labelled
read-only rather than free. A non-palette colour, or a legacy local slot/colour
collision, falls into the first genuinely empty visual place. This is a UI
convention: the protocol reports unique player colours but no numeric slot.
A `?` means route geometry is unknown, not that the place is free.
The full detail rack adds route names, replace/remove actions, a lamp per slot,
a send-all lamp, and the same physical occupancy/foreign state.

The seven local visual states are free-to-plan, planned, sending, confirmed,
replacement planned, failed/not confirmed, and controller route unknown. A
replacement or failed replacement shows two distinct colours: the planned
colour for the new climb and the still-live controller colour for the previous
climb. It never labels the new plan with the old wall colour. Assigning a climb
that already owns another stable slot is blocked; a physically confirmed climb
must be removed explicitly before it can move to another controller identity.

For the current climb the rack offers exactly one conservative suggestion: its
existing slot, then the place of this phone's only lit climb (see "One climber,
one route"), otherwise the first free local slot and unused colour that pass
capacity, geometry, overlap, and one-frame verification. Choosing the
recommendation only selects the slot/colour; assignment remains local and a
lamp remains the explicit write. Send-all uses the same aggregate conservative
preflight over every staged layer, so a conflict belonging to a different
detail page disables the action before the BLE path repeats the check.

Foreign users are displayed in the shared rack with their controller-reported
colours and are read-only. Only an entry that cannot be placed without hiding a
local plan gets the secondary overflow row. Local staging remains available in
the remaining places; the send preflight refuses to exceed four physical
players instead of evicting one.

Known hold overlap is rejected before BLE because Quantum cannot assign two
user colours to one diode. Send-all also validates capacity and overlap before
the first write, avoiding a half-applied rack. A controller route whose holds
cannot be resolved against the local model catalogue is treated as unknown and
blocks another projection conservatively; it is never treated as an empty,
conflict-free climb. A matching route UUID whose frames are blank or malformed
also remains unknown: catalogue identity alone is not proof of usable geometry.

On the board image, a hold belonging to multiple local preview layers is drawn
as adjacent ring segments rather than a blended colour. This preserves every
layer's identity and makes the conflict legible. Layer numbers in the rack are
the redundant cue for users who cannot distinguish a colour pair.

The saved/running playlist remains local and non-joinable. Both queue visibility
mutators and the GATT host-publication boundary reject attempts to publish it;
this is not only a creation-screen convention. Its player shows the same compact
strip and adjacent-segment Quantum overlay, and tapping the strip opens the
current occurrence's detail page for assign/replace/remove controls. Those
controls remain available only while no shared session owns the wall. The local
rack is never made discoverable to another phone. A staged replacement can be
discarded independently, preserving the previously confirmed live route, while
physical removal remains an explicit `TURN_OFF_USER` action.

## Extension path for other boards

The capability and state boundary can support a future independent-layer
adapter, but the 0.2.2 rack rendering and four-colour/four-slot policy are
deliberately Quantum-specific. Another board would need its own verified
capacity, palette, identity, removal, confirmation and UI adapter. Boards
without Quantum's capability do not render the rack and continue through the
legacy single-projection path byte-for-byte.

BoardCell/mesh still carries one canonical `BoardProjection`; multi-layer
ownership is intentionally local to a direct physical controller in this
version. Extending the signed BoardCell wire model needs an explicit protocol
version and mixed-client rollout rather than silently changing its existing
serialization.

CruxRelay is likewise unavailable for Quantum in this version. Its current
transparent transport forwards Aurora/Kilter packet streams and cannot carry a
scoped Quantum route/user transaction or authoritative player-list readback.
Both the relay capability gate and the final raw-write call are brand-fenced so
an external app cannot bypass foreign-user coexistence through `fff2`.

The climb editor's generic live LED mirror and the global role-colour resend
do not write to Quantum. Those legacy paths have no explicit rack slot and no
owned route/user tuple, so using the protocol's anonymous sentinel could
replace another client's projection. A saved Quantum climb is staged and sent
through the scoped layer controls on detail instead.

## Verification status

Since 0.2.5 CruxCoach plays routes with `BOARD_SWIPE` and the controller's own
auto-off time, the controller's everyday player path. That path, removal of an
unlisted route and PaintBox with several colours are covered by tests against a
fake GATT controller, not yet by a real board. The paragraph after the known
limits describes the earlier `ACTIVATE_WALL` evidence.

The colour model ("Colour instead of layers") was exercised on a phone
against BoardSimulator (Quantum M, several connections, 300 s auto-off):
light, follow on swipe, wait for a shared hold and light afterwards in the
promised colour, a second route with the plus, remaining times with two
routes, an unknown route of a second app, disconnect and reconnect. Not on a
real wall. Open there: whether the route list counts the play time down, and
what the controller does with a hold shared with an unknown route. That a
climb keeps waiting after the climb pages are left is covered by unit tests
against a fake wall (`QuantumWaitingClimbsTest`), not yet on a phone.

Known limits:
- Away from the climb pages nothing shows that a climb waits; it lights, and
  the next climb page shows it again.
- An S Fitness is handled like the other models (four layers, one colour per
  route). Start and finish holds get their own colours only when one climb is
  alone on the board (see "Start and finish holds"); middle holds never do.
- Routes the controller does not list, and the PaintBox colours this phone lit,
  are known only while the app runs. After a restart such a route cannot be
  turned off from the app; it goes off at the controller's auto-off time.
- A replacement on a layer that already has a route sends no `TURN_OFF_USER`
  first. A controller that refuses it (`USER_ID_IN_USE`) needs the layer
  removed before a new route.

The packet layouts, ordered `fff5` model read, `fff1` subscription, `fff4` read
path and parser match the clean-room eWalls 2.0.14 analysis and BoardSimulator.
A real Quantum XL HCI capture additionally verifies the five-byte route-list
write and the controller's complete `0x47` state response through `fff4`
without an `fff1` notification. The capture for build 1000032 additionally
confirms that a zero-duration activation lights the LEDs but remains absent
from the active-player list, and a 300-second `ACTIVATE_WALL` was absent too.
That is why 0.2.5 plays with `BOARD_SWIPE` instead. Full Quantum multi-layer
behaviour remains `hardware_verified: false` until the same four-user,
conflict, reconnect, CCCD/readback and multi-chunk suite is captured against
each controller generation. The parser accepts known broadcast shapes with a
minimum length, and the link fails closed when a requested route list or the
notification setup cannot be confirmed.

The remaining hardware matrix includes notify-versus-indicate behavior across
controller generations, `TURN_OFF_USER` to activation timing, atomic append/failure
semantics for routes above 92 diodes, no-response write callback behavior,
read-after-write visibility, duplicate or delayed un-tokened route-list
responses, and multi-client interleaving/polling impact. Direct community UUID
matches intentionally remain unknown for foreign users unless future protocol
evidence establishes a controller-user-to-publisher binding.
