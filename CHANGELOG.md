# Changelog

All notable changes to CruxCoach will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

Built, but switched off: spray walls and the wall games (Knot among them). They come in a later version,
once they are good enough.

### Added
- Spray walls, from the main menu. Photograph your own wall (camera or photo
  library, crop and turn), and the phone suggests the holds. Download the hold
  model once (33 MB) and it finds holds of every colour with their real shape,
  on the phone and offline from then on; without it, or if it cannot run, a
  simpler detector suggests round holds. The model can be removed again under
  Settings → Delete local data. Take all or one by one with a sensitivity
  slider, then fix by hand (tap to pick, drag to move, slider to size, press
  and hold or "Add" to place, undo/redo, pinch to zoom). Set problems with start, hand, foot and finish
  holds, a name, an optional grade ("Project" without one) and a description;
  sort and search them, and log sends and attempts in a private logbook. Every
  hold edit, reset with a new photo and restore is kept as a version: problems
  that lost a hold show "1 hold gone" with the hold drawn dashed, problems from
  before a reset move to "Earlier" and open on their photo, and any version can
  be restored. A wall stays on the phone unless you make it public: then its
  photos, holds and problems are published with your CruxCoach account, others
  find it under "Spray walls here" at its gym on the map and set problems on
  it. The photos of a public wall must not show people. Withdrawing a wall
  also deletes its photos from the Blossom servers; if that does not work, the
  wall stays public (and is not deleted) so you can try again. Deleting a
  public wall withdraws it first; while the wall is withdrawn and then
  deleted, the app says "Withdrawing the wall, then deleting it …". Your
  logbook is never published. Spray walls are not in the CruxCoach backup, the
  data export or Android backups, so a private wall is lost with the phone.
- Wall games, from the main menu or a problem's menu ("Play as a game"):
  "Floor is lava" (lit rows rise from the bottom, five speeds), "Endurance" (a
  problem appears row by row, five waiting times), "Hold thief" (a random
  problem across the whole wall at 60 % down to 10 % hand holds; steal holds
  to make it harder) and "Traverse" (a problem lights move by move from its
  start to its top, only the last seven moves stay lit, adjustable tempo).
  Countdown with beeps and a stopwatch; for Shiny Wall, Kilter, the other
  Aurora boards and MoonBoard (not Quantum). Without a connected board the
  game runs on the screen; games are never logged.
- Knot, a new wall game for 1 to 8 players: a low field of colour stripes
  lights up (four colours, three on the MoonBoard). After a beep the phone
  calls a player, a hand or a foot and a colour ("Player 2 – right hand –
  blue"), from recordings in English or German that come with the app, so no
  speech engine is needed; the called holds blink. The field grows with the
  number of climbers, so they get in each other's way, and stays low; as many
  climb as the wall is wide (0.8 m each, 4 on a 12 ft board). Whoever comes
  off taps their name: the last one on the wall wins, solo you count the
  calls you hold. More players wait in line and step in for whoever comes
  off; then the most calls held win. Three sliders, harder to the right: the
  speed (10 to 3 seconds per call, or "Tap for the next call" for someone
  below the wall), the spacing (close, medium, wide), which sets how far each
  colour is from a climber, about 50, 75 or 100 cm, with the colours repeating
  across the field, and the holds per colour (many, normal, few: 4 + 3, 3 + 2
  or 2 + 1 hand and foot spots of each colour within every climber's reach).
  The board preview follows the sliders, shows each climber's part and how
  many holds light. With the board's catalogue, every game draws a fresh field
  away from the last one's holds ("Draw again" for another), leaves out the
  hardest hand holds and keeps the colours and the climbers' parts about
  equally hard. Optional names, a
  safety hint before the first game and a hint on steep walls. For Kilter,
  the other Aurora boards and MoonBoard (not Shiny Wall or Quantum).

### Fixed
- Knot: every spacing is a real step. Medium and Wide widen the field where
  it is too narrow for the colours to spread (solo about 1.2, 1.8 and 2.4 m),
  until the colours really are farther apart than at the closer spacing; a
  spacing is greyed out only when the wall has no room for it. A slider's
  thumb no longer jumps back: it stops at the nearest step on offer, goes on
  past a greyed step the way the finger moves (or a key or screen reader
  steps) and stays put while the finger rests over one; a slider with only
  one step on offer is shown disabled with the reason, and a holds step
  greyed because the spacing would reach no farther says so.
- Knot: the field is narrower, 0.6 m per climber and at least 1.2 m (1.2 m
  for one or two climbers, 1.8 m for three), so the climbers get in each
  other's way; where it doesn't fit in the middle of the wall, it moves up to
  10 cm to one side. Hand spots go on hand holds only: never on Kilter's
  screw-ons, and with the board's catalogue never on a hold its climbs use
  mostly as a foot or rarely as a hand. The called holds no longer stay dark
  when the board misses the end of a blink: half a second after every blink
  the field goes out once more, a write that fails is tried again, and after
  the end blink the wall is sent dark once more.
- Knot, at the start positions: the screen shows the field that is lit, not
  already the next game's; the speed slider works there; "Go" right after a
  slider starts on that slider's field; and the next game keeps away from the
  field as it lit. A colour's only foot hold within a climber's reach never
  gets both feet, a drawn field never lights more holds than the board takes,
  and the number of players stays adjustable when no field fits.
- Knot: an Out that ends the round can be undone from the result, and every call is said to its end, also
  at the highest level.
- Wall games no longer leave the last climb named as the one on the board.
- Spray walls: if the photo server of a public wall no longer exists, "Withdraw anyway" and "Delete
  anyway" go on without it. Holds corrected while the wall is being published reach the others, and what
  did not get out offline is sent when the connection is back.
- Spray walls: the wall details ask before unsaved changes are dropped, the photo keeps more room while
  you mark holds, grades have the same colour as in the board browser, and a deleted wall leaves the list
  on the map.
- Spray walls: holds you marked, a climb you are setting and changed wall details are still there when
  Android ends the app in the background before you save.
- Spray walls: with the keyboard open, the search for a climb and the one for a gym show their results.

## [0.2.6] - 2027-01-02

The CruxCoach community comes into the app, and a Quantum wall shows several routes at once, told
apart by colour. It is also a fix release for 0.2.5 and changes how logs at different angles count.

### Changed
- Logs count per climb and angle, as in the board makers' apps. A climb you sent at 40° no longer
  shows as "sent" at 25°. This applies to the board browser's status filter (New, Tried, Sent,
  "exclude sent"), the playlist generator's projects, and the statistics: problems per grade, problem
  counts, the session summary and the recap now all count climb and angle together, as the flash and
  the year in review already did. MoonBoard is unchanged, because its angle is part of the problem.
- The Try and Top buttons on a climb's page count the angle on screen first and then all angles,
  for example "Try (0 · 3)". When both numbers are equal, they show one.
- Strength comparisons use published data instead of our own estimate: Power Company Climbing and
  Lattice Training, about 1,300 boulderers, for men and women separately (mixed without a gender in
  the profile). The quick estimate shows the range of grades where a value is common ("common
  between 5a and 7b") instead of one grade. The climber profile shows where a value sits for your
  grade, together with the usual range in % of body weight, and how much it explains: finger strength
  about half of the differences in grade, pull-up strength only about a third. This applies to the
  benchmarks, the bottleneck view and the starting load for hangs too.
- Quantum: one climber, one route. The lamp on a climb's page lights the climb and, once it is lit,
  turns it off again; it then has the colour the route has on the wall. Lighting another climb
  replaces your lit one instead of adding a second route, and swiping to the next climb, or Next in
  a playlist, takes the lit route along. A swipe never lights a dark wall.
- Quantum: colour instead of layers. The page no longer shows the rack with its four layers. Every
  route on the wall is a dot in its wall colour above the page's three buttons: yours first, then other
  climbers', marked with a person, and "?" for a route the app does not know. The lamp shows the
  colour your climb will get before you press it. Once a route of yours is lit, a plus appears
  beside the dots: with it, the next lamp takes the next free colour and lights the climb next to
  the others instead of replacing your route. A wall shows up to four routes. A climb somebody else
  has lit says "Lit" and has no lamp. The app cannot see the holds of a route it does not know: your
  climb is sent next to it and waits if the wall refuses it. Like all Quantum support this is
  experimental and not yet tried on a real board.
- Quantum: a tap on the dots, or "Routes on the wall" in the menu, opens the wall overview: every
  route with its colour and the time it stays lit. A row of another climber's route opens that
  climb. A row of your own route offers another colour, the full play time again and off. "Clear
  wall" also turns off other climbers' routes and asks a second time. Lighting a second route starts
  the play time of the first one anew on the wall, and the app shows that.
- Quantum: while the app is connected to the wall, a colour in the board picture means "lit". A
  climb that is not lit is drawn light and colourless, with smaller rings for foot holds; routes
  other than the climb on the page are drawn fainter, and a hold of your climb that another lit
  route holds gets a second ring in that route's colour.
- Quantum: "Disconnect" turns your lit route off first, so its holds are free for the next climber.
- The lamp without a board: "Connect" on a climb's page lights the climb as soon as the board is
  connected, on every board.
- Settings → Community also opens the community itself, and so does the hint after a bug report or
  feature request. In 0.2.5 both pointed to the browser, to join with the Buzz app. Invite links
  still open in the browser, where joining works too; "Join" in the app needs no link.
- Settings → Delete local data: "Delete personal logbook data" also forgets the remembered boards of the
  chosen manufacturers and their names.
- The page with setters under "Lists" is called "Discover setters", so "Community" means one place.
- One spelling and one style for titles in the English app. The German app uses one word each: "Top" for a
  climb you log, "Begehungen" for how many, "Geschafft" for the badge.
- Beta videos are a list of links with name, provider and angle, without preview pictures; most of those
  pictures no longer loaded. The app no longer asks picture servers for them and deletes the ones it had
  kept (up to 64 MB). About 4,000 new links for Kilter climbs come with the catalogue, also in older
  versions.
- A climb's page no longer writes "Sending to board" and "Sent to board" under the board picture. The
  lamp shows that a climb is being sent, and the picture keeps the room. What went wrong, and holds
  without a light, are still said there.

### Added
- Several climbs lit at once on Kilter, Tension, Grasshopper, Decoy, So iLL, Touchstone, MoonBoard and
  Shiny Wall. With the plus above the lamp on, the next climb joins the one on the wall if they share
  no hold. The list and a swipe on the climb page then go only to climbs that fit; "Fits beside" above
  the list turns that off. From two on each climb has one colour, on the wall and in the app, with its
  start white and its top red (both green on a MoonBoard). Up to two, three or four by the width of the wall;
  two on MoonBoards and older Aurora boxes. A climb alone lights as before; its lamp now turns it off, except
  on boards that take several phones at once, where it sends the climb again as before.
  Tried with a simulated board, not yet on a real wall. Idea and first version by floriprg (#229).
- The CruxCoach community in the app (main menu → Community), without a second app. After the update,
  "New in 0.2.6" opens it with one tap. "Join" leads through the community rules and a nickname to
  the rooms. The community gets an account of its own with a separate key, so its members and its
  server do not see your public CruxCoach profile, zaps or shared climbs; using your CruxCoach
  identity instead is an explicit switch that cannot be undone. "Already a member?" takes the key
  you exported from the Buzz app, and "Back up community account" exports your community key with a
  password. "Leave community" and "Remove from device" each say what stays on the server.
- Community: rooms, forums and threads. The room list shows unread counts and mentions, and you can
  mark favourites. Reply in threads, react, mention people, edit and delete what you wrote, report a
  message, hide a person and load older messages. What you have read counts as read in the Buzz apps
  too. Favourites, mutes and hidden people stay on this phone.
- Community: mentions and members. An `@` suggests the people in the room by name, also further into a
  name with a space, and someone without a name by their npub. In messages the names of the people
  mentioned stand out, and a tap on one opens the person: write to them, copy their npub or hide
  them. The number of members under a room's title opens the list of who is there.
- Community: under "More rooms" an "i" next to a room's name says what the room is about before you
  join it.
- Community: direct messages with up to eight others. A direct message can be hidden but not left,
  and each one shows "Server can read".
- Community: pictures, videos, voice notes and files open in the app. Send pictures and files from
  the photo picker, the camera or the file picker, without a storage permission; a picture is sent
  without its metadata. Videos and voice notes cannot be sent yet, and a running upload cannot be
  stopped.
- Community: search, from the magnifier in the room list and in a room. One screen finds messages,
  rooms and people; opened from a room or a direct message it starts limited to it. A hit opens the
  message in its room, direct message or thread; a hit further back than a room's newest page opens
  the room, not yet the message. Messages and people are searched on the community server, which
  learns the words, the room a search is limited to, who searched and when; rooms are searched on
  the phone, and the search screen says where a search runs. Offline, the phone searches the
  messages it has stored and the people it knows; nothing is sent until the connection is back, when
  a term still in the search field is searched on the server. The server searches a message's
  original text only: words that came in with an edit are not found, and accents are not folded.
- Community: notifications without Google services, for mentions, replies in your threads, comments
  on your forum topics and direct messages. One switch, on by default. In the background the app
  asks the community server about every 15 minutes, and Android may delay that further, so a
  notification can be late. No notifications when you sign with Amber.
- Community: a notification level for every room: all messages, mentions and replies (the default)
  or muted. Choose it with a long press on the room in the list or with the bell under the room's
  title. The bell at the top of a thread or forum topic follows it, so its replies notify and count
  as unread, or keeps it quiet, so nothing from it notifies. Threads you wrote in are followed as
  before. These choices are stored on this phone only and are not shared with the Buzz apps.
- Community: the room list and the recent messages of a room are kept in an encrypted file on the
  phone and show without a connection too. Right after the app starts, opening that file can take a
  few seconds. A message written offline goes out by itself once the connection is back.
- Community: what the server sees. Nothing in the community is end-to-end encrypted. The operator of
  the community server can read everything, private rooms and direct messages included. Any member
  who has the link to a picture or file can open it. Deleting hides a message for everyone, but it
  stays on the server.
- Community: rooms keep their place. A room, direct message, thread or forum topic opens again where
  you left it, or at the "New" line if someone wrote since. The room list keeps its place when you
  come back from the account page. Places last until Android ends the app, and a place far up in a
  long room is not kept: the room then opens at its newest messages.
- Community: unsent text stays. What you wrote in a room, direct message, thread or forum topic and
  did not send is there when you come back, also after Android ended the app, for 30 days. A pen in
  the room list marks a room or direct message with a draft. Attachments you picked are not kept,
  and neither is a new forum topic you had begun.
- Community: sending without waiting. A message you send is on screen at once, with a clock while it
  is on its way and one tick at your last message once the server has stored it. The tick says
  nothing about who received or read it. A reaction shows at once; if the server refuses it or does
  not answer, it is taken back and a short note says why.
- Community: back online sooner. When the phone loses its network, the community says "Offline" at
  once; when the network is back, it signs in again within moments instead of 20 to 60 seconds
  later. A server that takes the connection but never answers counts as offline after 20 seconds. The
  connection line with "Retry" is in rooms, threads and at the bottom of the room list, where it does
  not move the list.
- Community: with Amber, a card reminds you to back up your community account; without a backup it is gone
  with the phone.
- Community: join with your account in Amber. Where CruxCoach signs with Amber, the start page offers
  "With Amber" next to the community's own account, which stays the default. It asks first, as this
  links your public profile for good. On a new phone "Already a member?" signs in with Amber, without a
  key to paste. You have two minutes to approve in Amber, not 30 seconds; after that, or when you leave
  Amber without a choice, the community says "No answer from Amber" instead of "refused".
- Community: direct messages show their newest message and its time under the name, and the one
  written in last is on top.
- Community: the room list opens with its rooms instead of a spinner once the app has been open for
  a few seconds, and Back after a tap on a community notification leads to the room list instead of
  out of the community. Its screens change with a short fade.
- Community: notifications while CruxCoach is open. A mention, a reply or a direct message in
  another room than the one on screen notifies within about two seconds. After you leave the app,
  three extra checks at about 1, 3 and 8 minutes bring a reply sooner; then the check every 15
  minutes takes over. For this, with notifications on, the app signs in to the community server
  whenever CruxCoach comes to the screen, also when you do not open the community. Still no
  notifications with Amber.
- Quantum: the lamp no longer refuses. When another route holds a hold your climb needs, or the wall
  already has four routes, the lamp shows a clock and, where the times are known, how long it will
  take. A press lets the climb wait: it keeps the colour the lamp showed and lights by itself once
  the holds are free, also after you went back to the list or opened another climb. One climb waits
  at a time. The wait ends when you press the lamp again, when you disconnect, when a session takes
  the wall over, when you open the PaintBox editor, and after 30 minutes. Away from the climb pages
  nothing shows that a climb waits.
- Give a board your own name: the pencil in the connection sheet. That helps when two boards show the same
  Bluetooth name, such as a Tension Mirror and a Tension Spray. The name stays on this phone; other phones
  and other apps see the Bluetooth name.
- The app remembers up to ten boards per manufacturer instead of one. With the same pencil you can choose
  what type a board is, for example a Tension Board 2 Mirror. If a board of another type connects than the
  app is set to, the sheet asks "Switch" or "Keep" and changes nothing until you tap. The app never stores
  its own setting as the type of a board. A board you no longer need can be forgotten.
- Several Kilter boards in one gym: the list calls each board by its layout and size instead of a number.
  They come from Kilter's gym list, found by serial number. This works only for boards whose gym has
  entered the number, about three quarters of the walls in that list; a board the app cannot place says
  "Type unknown". Not yet tried on a real board.
- Shiny Wall and Quantum boards show their type in the list too. Shiny Wall names the variant in its
  Bluetooth name. A Quantum Belay Board is known by its name, the other Quantum models once they were
  connected, because only then does the board say which one it is. Tension, MoonBoard, Grasshopper, Decoy
  and So iLL boards say nothing about their type, so the list shows only the brand until you choose one.
  Not yet tried on a real board.
- A warning when the app is set to another board than the one you use: the list marks the boards that
  differ from your setting, the connection sheet warns, and a bar stays above the climb list, on the climb
  page and in the playlist player for as long as the wrong board is connected. Starting a playlist no longer
  connects on its own to a board known to have another layout or size.
- The list of boards shows how near a board is as three bars instead of a number. A board with a serial
  number stands there once, also when it answers from two Bluetooth addresses.
- Sort the board browser by grade or by name. A newly chosen name or grade starts ascending.
- Sort the board browser by "Not climbed for long": the climbs you never logged at the angle come first,
  the most popular leading, then the ones you climbed longest ago. Sends and attempts both count. The
  direction turns it round to "Last climbed". With the status set to Sent or Tried, the list shows just
  those, the longest ago first.
- Quantum: the board picture writes START and TOP at the start and finish holds, also when the wall
  shows the route in one colour because a second route is lit.
- The board browser shows what you logged on each climb (#120): a filled check "Sent" or a dot "Tried" for
  the angle you set, and a weaker outlined check with the angles where you sent it only at other angles
  (up to two, then "+n"), or an outlined dot with the angles where you only tried it.
  On a climb's page the angle picker marks the angles you sent or tried it at, and
  a short line under the name lists the other angles, for example "Sent at 40°, 45° · tried at 30°". The
  status filter is unchanged. MoonBoard shows only the angle you set, because its angle is part of the
  problem.
- The Waistline import reads the food diary too.
  - From the database backup: every logged food with its meal, amount and nutrition, your Waistline
    foods for the food search, and each recipe as one entry. A second import of the same backup adds
    nothing twice.
  - From the diary CSV: the nutrition day totals, as one entry per day. A later database backup for the
    same day replaces the day total.
  - "Import from Waistline" is now under Nutrition (⋮ menu) and in the training settings.
- All body readings on one page: "All entries" on the body page and "All weights" under the weight
  chart, by month, filtered by weight, composition or circumferences. Tap a reading to correct it, or
  delete it with undo.
- Quantum: start holds light white and finish holds red on the board when only your climb is lit,
  as the board's own app marks them. That app lights starts green; CruxCoach uses white, because
  green is also the colour of a route and the climb picture shows starts white. Before a second
  climb joins, yours or another app's, your climb is lit again in its own colour. Like all Quantum
  support this is experimental: the frames follow what that app sends, but they are not yet tried on
  a real board.
- Quantum: while the board shows your climb with a white start and a red top, the board picture
  on the climb's page and in the playlist player draws them the same way. Next to a second
  route the picture is in the route's colour again, like the wall.
- Quantum: the app still knows after a restart that its lit climb shows a white start and a red
  top, so it lights it in its own colour before a second climb joins. The board keeps a climb
  lit for its play time while Android may stop the app in your pocket.

### Fixed
- Connecting with Bluetooth off: once the permission had been refused for good, "Turn on Bluetooth" did
  nothing. The sheet now says so and opens the app settings; after the grant it turns Bluetooth on.
- Shiny Wall: CruxCoach sent the holds of a route with the wrong role codes (2/4/6/8 instead of
  1/2/3/4), so a real wall lit starts as hands and hands as tops, and feet and tops not at all.
  The codes now match what Shiny Wall's own app sends, checked hold by hold against it.
- Shiny Wall: the board picture uses Shiny Wall's own colours (start red, hand cyan, foot magenta,
  top yellow) instead of CruxCoach's, where red meant foot and green meant top.
- Shiny Wall editor: a climb may have up to four start holds, because Shiny Wall routes mark start
  feet as starts too (other boards keep two).
- Shiny Wall: a wall that keeps advertising while connected (so another phone can take it over)
  no longer counts as shared by several apps. Climbs light automatically again when opened or
  swiped, and "Disconnect automatically" works, instead of waiting for the Light button.
- Choosing another board while connected drops the link to the old wall again after you connected Amber or
  imported a key, and after you corrected the board in the app to the connected one. Before, the link stayed,
  and on another board of the same brand the wrong holds could light. Changing the key soon after set-up no
  longer starts the set-up again.
- Quantum: the next climb no longer has to wait until you removed your own previous one by hand, on a
  climb's page and in the playlist player. A conflict the app detects itself no longer claims that the
  board reported it.
- Quantum: the board picture on a climb's page and in the playlist player also shows other apps' lit
  routes whose holds are known, in their colour on the wall, not only CruxCoach's own.
- Quantum: when the connected model differs from the climb's, the board question no longer adds that an
  unknown model still needs choosing; the model read from the board is already preselected.
- Quantum: the board picture draws a climb's roles in colours no route on the wall uses: start white,
  hand blue, top red (as the board's own app lights a top) and foot orange. Before, start magenta and
  top green looked like the colours of two other routes.
- Quantum: the editor and the hold search took the nearest hold of any Quantum model, not only of
  the model you are on. A boulder made on a Quantum M could contain holds of the S Fitness or the
  Belay Board; it could not be lit ("no LED data") and would have been published with wrong holds.
  Each model now offers only its own holds. Boulders already saved with foreign holds stay as they
  are; make them again.
- Quantum: a boulder you made in the app is recognised as your own route once it is lit. Its id
  has no hyphens, the board reports it with hyphens, and compared as text the two never matched, so
  the app took it for another route and did not mark its start and top. Catalogue boulders were not
  affected.
- Quantum editor: roles are drawn in the same colours as on a climb's page (start white, hand blue,
  top red, foot orange). Since the new picture colours, red meant the top on the page and the foot
  in the editor.
- Board browser: your own log badge (sent, tried, sent at another angle) has its own line under
  setter and moves. Next to the setter it cut the name short and pushed the move count against the
  catalogue total.
- Quantum: when the app is set to another board and connects to a Quantum board, the board question
  no longer adds that an unknown model still needs choosing; the model read from the board is
  preselected (the same correction as for a differing model).
- Quantum: once the board turns your route off by itself (after its play time, 31 minutes unless
  the gym changed it), the climb's page no longer shows it as lit.
- Board picture: every hold ring has a thin dark edge, so light rings (such as Quantum's white start)
  stay visible on light board pictures like the Quantum S Fitness and Belay Board.
- After switching to another board, the "on the board" banner in the browser and on a climb's page
  no longer names the climb you lit on the previous board (a Shiny Wall climb showed as "Still
  visible" on a Quantum M, or "Your climb" while still connected). The last climb now remembers its
  board (brand, and model or layout where known) and shows again when you switch back. A last climb
  saved by an older version has no board and is shown as before.
- The nearby banner and the connection sheet show the grade of every climb they name, in your grade scale
  and for the angle on the board. It was missing for a climb you sent yourself, for one shown again after a
  restart and for one another app sent through "Share with board apps", and after tilting the board it could
  still be the grade of the old angle. A climb without a grade at that angle shows "?". A long name is
  shortened; grade and angle are never cut.
- "Share with board apps": a climb another app sends again after you changed the angle is shown with the new
  angle, not with that of its first send.
- Settings: screen readers call the auto-disconnect buttons by their purpose, not "rest duration".
- Editor: the hints for a missing start or top hold no longer name a colour, which did not match
  the colours on screen for most boards.
- Shiny Wall: after switching to it from another board, the angle sheet offered no angles until the
  app was restarted. Coming from an angle above 60°, the list stayed empty with no way out. The angles
  now appear as soon as the catalogue has arrived, and the angle moves to the nearest one the wall has.
- Swiping between climbs from the logbook opened every climb at the angle of the entry you tapped, so
  a quick log could land at the wrong angle. Each climb now opens at the angle it was logged at, and a
  climb opened at an angle it doesn't exist at moves to its own angle.
- After logging, undoing or deleting, history entries under an older ID of the same climb (merged
  duplicates) no longer disappear from the climb's page and its counts.
- Offline sharing:
  - Shiny Wall now also arrives when the share updates the app.
  - A receiver keeps the gym locations of boards it didn't take. On a test phone they had dropped
    from about 3,200 to 1,200.
  - A second share from the same phone no longer sends the whole board database again.
  - A Shiny Wall that didn't arrive shows an error and is loaded online.
  - No temporary files are left behind.
- The Shiny Wall account import waits for the Shiny Wall catalogue and offers to load it, instead of
  skipping entries that it then never picked up.
- The Waistline diary CSV from Waistline 3.11.1 is read. That version writes only today's row (a
  Waistline bug); the import says so and points to the database backup.
- Board picker: Shiny Wall says that its catalogue will be downloaded. The download question no longer
  claims you deselected a board you never chose. The catalogue is downloaded once instead of twice.
- Notifications on Android 15: the background check (announcements, replies from the developer, the
  community) could run while Android held the app's network back; it then found nothing and no
  notification came. The check now waits until it has a network, and starting the app no longer
  cancels the check that started it.
- Board browser: text search and hold search work together with every other filter of the list (grades,
  minimum sends, My climbs, CruxCoach, BoardSesh, Quantum, Sent, Tried), and the random climb respects the
  benchmark filter. Until you choose grades, a text search finds climbs of any grade. If the filters leave
  nothing, "Search without filters" looks for the same text again. A climb
  you tried under an older ID and sent under the current one is no longer listed as tried only.
- Board browser: the status filter follows entries you delete in the logbook or in the settings, and imported
  ones, without a restart.
- After "Share with board apps" had been used once, climb pages and many lists could take half a minute to
  load, Tension climbs most of all. They load as fast as before the first sharing.
- Coach: open projects are suggested per climb and angle. A send at an easier angle no longer hides the
  project at the steeper one; it closes the climb at its own angle and at every less steep one.
- Dates and times in messages, reports, statistics and the last backup follow the app language. Some texts
  were cut off or wrong, and PaintBox names the Kilter board like the rest of the app.
- Your own relay list stays when no relay answers.
- Connecting to a board that is switched off or out of reach no longer stops halfway without a word. The app
  finishes its tries, which takes a little over 20 seconds for a remembered board, and then says that the
  connection failed.
- Climb editor: a draft you save or a climb you publish while catalogues load waits for them, no longer
  fails afterwards and is saved only once. You can leave the editor meanwhile; before, that lost the
  climb. Editing a published climb no longer drops another unfinished one.
- The colours of the grade tiles stay yours when Android ended the app in the background and brings it back
  on a climb's page.
- After an export the message says how many entries the file holds and, for CSV and Excel, counts only the
  categories that are in it. Training, body and nutrition data are in the JSON backup only. The file
  records its time with the time zone.
- A mirrored climb stays mirrored when you pick another angle. The button said so, but the picture and the
  wall showed the original side.
- More than half of the Kilter routes opened without holds and without the play buttons, and the app said
  that they do not fit your board. They now show their holds and play.
- A climb counts as sent only once the board has confirmed it over Bluetooth. Before, the app could say
  "connected" and "sent" although the board was gone, for example after a phone stopped sharing it.
- After a connection that failed or was cancelled the next search starts at once. It took about six
  seconds and said "No boards found" meanwhile.
- After the hold check of the board size the climb that was lit before is lit again.
- PaintBox, the editor, the LED show and the hold check no longer leave the last climb named as the one on
  the board, and other LED colours no longer bring it back over a picture.
- "Share with board apps": a climb another app sends is named, with grade and angle, also when it is your
  own draft or a community climb, and also during a playlist or session. The next step of a playlist
  follows your setting for boards with several phones instead of taking the wall from the others.
- The queue follows a change of the grade scale at once, the banner of your playlist shows the grade, and
  the red line about app sharing goes when you change the board.
- Climbs and sessions nearby: the search runs in the background only with a connected board, and no longer
  finds nothing after several searches in a row. Phones nearby still see your climb or session after you
  answered "No" to somebody who asks for the board, and after Bluetooth was off.
- Coming back from a MoonBoard climb keeps your place in the list and your hold filter.
- Your own and community climbs show the same grade in the list and on their page, with its angle if it is
  not the one you chose.
- Logbook: the statistics and filter icons are there from the start, the entries no longer jump while it
  loads, a flash reads "Flash" right away, and the hold heatmap says when it has nothing to show (#103).
- The climb editor shows and lights Decoy, Tension, Grasshopper, Touchstone and So iLL boards in their own
  colours, like the climb's page.
- MoonBoard Masters 2019: the picture shows the right holds at E2, J2 and E3 (#74). The picture of the
  Kilter Original 16x12 is no longer pale.
- Setters without a name are shown by a real short npub instead of "npub:" and a piece of the key, and one
  climb is no longer "1 Climbs".
- Coach: with an injured wrist or elbow it plans no hangs, on two hands or one, and with an elbow no
  pull-ups, lock-offs or campus moves either. An injury no longer brings one-arm hangs, lock-offs or
  pull-ups above your level. What you add yourself follows the advice shown on the exercise.
- Coach: when the hangs leave a session, the finger warm-up on the hangboard leaves with them and a
  general warm-up takes its place. Balance exercises are swapped for work on the same joint.
- Coach: "Why?" says which area already has most of its sets this week. When there is no finger training,
  it names your injury or the break you come back from, not a missing hangboard.
- Exercises by text: the preview shows when an injury rules an exercise out, before you add it.
- Coach: if you climb only in the gym or on rock, the title of today's card and the dots of the
  week say climbing day, not board day. The comeback plan says more clearly how often to train, what the
  pain rules are and which signs are a warning.
- Training: finger strength reads the same in the tile, the chart, the exercise list and the climbing
  profile. "Starting value learned" names the value that is stored, and with pound plates planned loads
  are ones you can put on the bar.
- Training: effort, pain and note from the end of a training are in its summary, also when you open it
  from the history. Your check-in answers stay visible after saving, each exercise of a circuit shows what
  one round is, and the weekly review counts only days off as paused.
- Training: switches also toggle from their text, and number fields say which values they take.
- Titles the app gave your trainings follow the app's language; titles you typed stay.
- Nutrition: after a hard day protein, fat and carbohydrates add up to the energy target; the
  carbohydrates give way. Water glasses count right after a change between millilitres and cups.
- Nutrition: foods from the built-in table are named in the app's language after you change it, and the
  search finds them. All values are rounded the same way, and US units show amounts per 3.5 oz.
- The energy calculation offers the same choices for sex as the settings.
- The barcode scanner says when the camera shows no picture, and after a refused permission its button
  leads to the app settings.
- A single weighing is one dot in the weight chart instead of two, and the exercise filters show a tick
  when selected.
- "Share offline" with many board catalogues no longer ends the app on a phone with little memory (seen
  with eight catalogues and 3 GB). The file to send is about half as large, and if storage is short, the
  app says how much is missing.
- Gyms and walls received from another phone no longer replace your newer details; only missing ones are
  added.
- Online backup: after a restore the next backup replaces the old file on the servers instead of leaving
  it there. A restore that was running when the app was closed is shown again during setup.
- The update page says why an update was refused.
- Year in review: shared images name no day when "Show exact dates" is off.
- Messages to the developers: a tap or Back ends a text selection, a waiting reply says "Sending…", and a
  crash report that could not be sent is offered again.
- On Android 9 to 12, notifications use the language chosen in the app.
- In dialogs with a text field the keyboard no longer covers the buttons, also the first time it opens and
  in date dialogs. Long content scrolls and the buttons stay in sight, also at a large font.
- At a large font words no longer break in the middle without a hyphen, and labels, numbers and buttons
  are no longer cut off on many pages: settings, climb page, history, logbook overview, map, PaintBox,
  training and more. How long the history is kept follows the app's language; it was always German.
- The guided tour no longer swallows a tap that was on its way when it appeared. A tap on its hint goes to
  the next step where nothing has to be done first.
- Board browser: search, sorting, the number of climbs on the filter page and the hold search are much
  faster on large catalogues, above all on older phones, where they took 3 to 27 seconds. Sorting by name
  no longer puts capital letters first, "%" and "_" are searched as typed, and the random order shows
  every climb of a narrow filter once, also on Android 13 and older.
- Nutrition: when the app was ended while it unpacked the product database, the unfinished file (up to 64
  MB) counts under "Delete local data" and can be removed.
- Map and exercise page: at a large font the number of places and long exercise names can be read in full.
- Every grade has one colour, in the list, on the climb page, in the logbook, the statistics and the
  session recap. Two climbs of 6a could be green and orange, and one log could turn a grade red. The
  colours still follow what you climb, now up to the day before.
- A draft deleted on its page leaves "My climbs" at once.
- Coach: when an injury rules out the finger training you chose, the card says so first, also in a lighter
  week. The reasons no longer say "filled to your time" next to a session that is shorter than you chose.
- A board session without a logged climb counts as a climbing day from 15 minutes on. Looking at a
  playlist for two minutes counted in the week strip, the week goal and for the coach. Past days follow
  the same rule.
- Board size check: all buttons fit on a 1080x1920 phone with a button bar; "Close" was cut in half. The
  picture takes the room that is left.
- Playlists: the same climb at two angles counts as two problems. It was shown as "attempt 1 of 2", and a
  send at one angle removed the other from the queue.
- Share offline without its permission names the permission as Android shows it and opens the app
  settings, instead of a technical name and a bug report button.
- The year in review card shows the right title at once after the start, not the one of a finished year.
- The logbook no longer slides down when the year card appears above it after a fresh start.
- The climb editor asks before unsaved changes go: when you leave an edited climb, open another draft or
  start a remix. Your own draft opened with "Edit climb" can be saved as a draft again.
- Connecting a board of another brand asks before it closes an edited climb with unsaved changes. A save
  that ends after the board changed goes to the board the climb was made for.
- The climb editor keeps unsaved work when Android ends the app in the background, also the changes to an
  edited climb and which draft it was. If the climb changed in the meantime, the work goes on as a new
  climb and the editor says so.
- A climb you move to another angle opens with that angle and is no longer listed at the old one. An angle
  with logged ascents stays.
- Another order on the filter page no longer counts the climbs again; the number stays on the button.
- Timed board sessions are part of the file export and import, together with the logbook. A CSV archive
  with sessions needs this version or a newer one to be read.
- What an interrupted catalogue import left in the cache is cleared at the next start; it stayed for good,
  90 MB on one phone.
- Exercise search: with the keyboard open the results are in sight. The tab bar and the round buttons make
  room until it closes, also on the other training pages and in the board browser.
- The other searches show what they find above the keyboard too, also at a large font: foods, gyms, boards
  and the community.
- An easy set no longer lowers a strength value: a set done with reserve only says "at least this much".
  The progress page, the exercise list, the climbing profile and the strength values page show one number.
- The app uses far less battery while nothing happens, on screen and in the background.
- Climb editor: "Finish" can be picked at a large font too; without it no climb could be completed.
  "Publish" keeps its distance from "Save as draft" there.
- Climb editor: a new climb no longer comes back with its last hold after you removed them all.
- A logbook from a file or a restored backup gets its missing grades, holds and routes at once from the
  catalogues on the phone; updates of every board fill them in too, not only those of Kilter.
- Saving or deleting a climb of your own no longer takes seconds with many catalogues, and a Kilter export
  is read much faster.
- The board picker opens on the board that is set now and announces no download for a catalogue that is
  there.
- Your own workout and the running training also say when an injury asks for care with an exercise.
- The climbing profile writes grades in lower case, and "Strength values" counts exercises instead of
  entries.
- Body page: a value that is out of range names the range.

## [0.2.5] - 2026-11-27

### Added
- Training & nutrition ships as a beta: the main menu marks it "Beta".
- Board size check: not sure which size your Kilter or other Aurora-family board is,
  or other holds light up than the app shows? The board picker and the climb's ⋯ menu
  now light a few marked holds for a size, so you can compare with the board and switch
  to the size that fits.
- The board picker shows how common each board, Kilter size and MoonBoard version is in
  gyms, from the gym list the app already loads. Picking a rare size or version asks you
  to check that it is really your board; for the newest MoonBoard versions, which few gyms
  list yet, it only asks you to compare the holds.
- Shiny Wall support: pick your Shiny Wall Standard wall (Mini, Standard, Max,
  Full or Max Full), browse its problems with the usual filters (grade, angle
  0–60°, holds, benchmarks, status) plus its categories (technical, physical,
  crimpy, endurance, cruxy, foot rules) and light them over Bluetooth from the
  problem page, while browsing, in playlists and in shared sessions. Set your
  own Shiny Wall problems in the editor, see the hold heatmap and use "Clean
  holds". The Shiny Wall catalogue is refreshed every day from Shiny Wall's
  standard routes (no drafts, no personal data) and is downloaded only once you
  choose a Shiny Wall; offline sharing passes it on to phones with this version (older
  versions never receive it, so they cannot mix it up). If a wall's Bluetooth name
  suggests another variant, CruxCoach warns like for any other board and
  remembers per wall if you keep yours. The wall shows each hold as a photo, laid out the way the Shiny Wall
  app draws it, instead of dots: on problem pages, in the editor and in the
  board picker.
- Shiny Wall account (Settings → Board accounts & imports): sign in with your Shiny Wall email
  and password and import your Shiny Wall logbook (sends with their attempts,
  projects and your grade), your favorites, your lists and your own routes.
  Attempts on the day of a send count towards it; attempts on earlier days
  stay projects of their own, one per day. Star ratings and comments stay in Shiny Wall.
  Email and password go to Google's Firebase servers, which run Shiny Wall's
  sign-in and data. Read-only: CruxCoach never changes anything in your Shiny
  Wall account, keeps a sign-in token on the phone (never the password), and
  "Import new entries" fetches what is new without duplicating or restoring
  the entries and lists you deleted (deleting your Shiny Wall logbook data in
  Settings starts afresh). Standard walls only; accounts that sign in with Google
  can't connect.
- Board map: gyms with a Shiny Wall now appear on the map, and the bundled map
  data is refreshed (2,933 venues).
- Logbook overview: the logbook now opens with one card instead of six tiles:
  your hardest send and hardest flash, the last 30 days against the 30 before
  (climbing days, sends and hardest grade; green means more or harder), your
  climbing days per week (from two weeks of history on) and your milestones (new grades, 50, 100, 250 and more
  sends, your biggest day, weeks in a row). It appears as soon as the logbook has
  loaded; tap it for the statistics, which show a loading sign until they are ready. The period
  filter of the list moved into the logbook filter, next to result, board and
  angle. Entries no longer repeat the date of their day, and at the largest font
  sizes an entry puts its name and result below its grade instead of squeezing
  them.
- Statistics, reorganised so every number and chart appears once: the period
  and board filters on top (each board chip shows its sends and best grade),
  the period in six numbers with the change against the period before (sends,
  tries, climbing days, problems, hardest grade, flash rate) and its bests
  (hardest flash, most sends in one day, climbing days a week, most weeks in a
  row), then progress (the rolling level, one line per board), grades (problems
  per grade by flash, later send or still open, or every send with repeats in
  your intensity-zone colours; tap a grade for its sends and the problems behind
  them), tries, activity (calendar, climbing days per week, entries or sends over
  time), angles and holds. The charts over time span the whole period, from your
  first entry at the earliest until today, and count sends without a grade too.
  A period without entries says so and offers the whole logbook. The statistics
  and the session recap work at the largest font size and on narrow screens:
  rows of numbers take fewer columns instead of breaking words, and labels and
  chart axes grow with the text.
- Tries until the send: per board, how many of your problems you flashed or sent
  on the 2nd, 3rd, 4th–5th or a later try. Tries from earlier sessions count, so a
  send after attempts on an earlier day is no flash.
- Stats across boards: if you climb on more than one board, the statistics show
  how many tries you need to send each grade on each board, as bars side by side,
  and the average tries per month as a small line chart (months without a first
  send stay as gaps; a long logbook scrolls sideways). Tries from earlier
  sessions count until the first send; repeats do not. Values that rest on fewer
  than three problems are drawn hollow; tap a board, grade or month for its
  numbers. Each board keeps one colour everywhere. With enough data on two
  boards, the statistics say how they feel for you ("MoonBoard feels about one
  grade harder for you than Kilter"), estimated from your tries at the same
  grades. The tries views also show if you climb on one board. Works with your
  existing logbook.
- Session recap: the button beside each day in the logbook, and the summary at
  the end of a timed session, show one card with sends, flashes, tries, your
  three hardest sends, the grades you sent and the milestones you reached,
  ready to share as an image. Tries from earlier days count here too, so a
  first-go send of an old project is no flash, and the card at the end of a
  timed session shows only the milestones of that session.
- Year in review: your climbing year across all your boards, imported logbooks
  included, as pages you tap through: volume, boards and angles, your hardest
  send per board, last year over the same span, your rhythm, highlights, the
  holds you touched on your sends, off-board
  training and your climber type (one of ten, picked by rules on your own
  numbers, with the rule shown). Every page can be shared as an image drawn
  on the phone, with your name, problem names and exact dates left out unless
  you switch them on. From 1 December to 31 January a card on the start screen
  and in the logbook invites you in (its X hides it for the year); all year the
  statistics keep the review with a year picker. With little data it shows a
  short "your year so far". A list view serves screen readers, and turning
  animations off in the system turns them off here too. Computed on your phone;
  nothing is uploaded.
- Community: Settings → Community explains the CruxCoach community on Buzz
  (talk to the developers, test new builds first, help shape what comes next)
  and "Join on Buzz" opens community.cruxcoach.org/join in the browser. After a
  new bug report or feature request, the confirmation offers the same link;
  "Already a member" hides it for good. Buzz is a separate app with its own
  account: nothing from CruxCoach is shared and nothing is sent.
- Training and nutrition are simple by default, with the depth one tap away:
  - Your start is one page with four answers, each one tap: how hard you boulder,
    how long you have been climbing, your age band, and where you train with what.
    Body data is asked where it is needed (nutrition, loads), not up front.
  - "Today" shows your training at once. Every exercise says what you did last
    time and what today adds ("+1 rep", "+5 s", "+1 kg"). One button starts it;
    "Adjust" holds everything else: time, place, kind of training, easier or
    harder, a circuit, single exercises. How you feel is one optional tap.
  - In a training one tap logs a set: the answer to "How many more could you
    have done?". Under the target stands what you did last time, and after the
    last set what the next training plans. Timed holds are asked too.
  - The summary opens with "Next time": per exercise today's sets and the next
    plan, in the numbers the next training will show. At the top of an
    exercise's range its next step is one tap away, and the coach suggests it
    from then on; after a training that was too hard the next plan is lighter.
  - The coach stays with your exercises, the same ones week after week, so their
    progress shows. While you are new to training here it picks well-known
    basics. "Another suggestion" and the variety setting still bring change.
  - Progress that stood still now moves: body-weight exercises and timed holds
    gain a repetition or a few seconds after a training with reserve, weights
    step up at the top of the range, a weight step that is too big is answered
    with repetitions first, and leg work is never planned "assisted".
  - A training that was too hard plans one step back, and the step back stays
    until it went well again. Nothing steps up by itself in a comeback
    session, with an open injury, in the first weeks after a break or in a
    lighter week; under 18 and in the first year of climbing only body-weight
    work steps. A value you enter or test, and a load you change by hand, win
    over the last training. Stretches and warm-ups keep their own numbers.
  - Starter workouts and the warm-up before climbing use what your place has:
    an exercise that needs missing equipment is replaced, not dropped.
  - The week you plan counts from the day you plan it: earlier days are not
    "missed". The coach's own week puts no finger training on the day before
    climbing, and a climbing day is only called a board session for those who
    climb on boards.
  - The energy check only reads days logged as a whole: two main meals or
    three meals.
  - Progress opens with "My exercises": where each started and where it stands.
  - Plainer words in German: "Kraftwert" for the value the coach plans from,
    "Ausgleich" for antagonist work, "Leichte Woche", "% Körpergewicht".
- Training beyond the board. A "Today" hub and an "Exercises"
  library inside the new training area. The library has over 200 exercises written for
  climbers – fingers, pulling, pushing and antagonists, core, legs and hips,
  mobility, warm-up, power, endurance and technique – in German and English,
  with "why it matters", steps, cues, typical mistakes, progression chains
  ("easier / harder"), load areas and an equipment filter ("what do you have?").
  Own exercises can be added.
- A training logger: start from nine starter routines (board warm-up, finger
  basics, pull & antagonist, antagonist 15 min, legs, core, mobility, a
  baseline test and an injury routine) or an empty training. Every set is prefilled with last
  time's values, one tap logs it, the rest timer starts by itself (the same
  timer as the board player), and a full-screen hang/repeater timer counts
  7:3 intervals with sound, vibration and optional voice. One-sided exercises
  are logged per side; hangs show the load as % of body weight. Personal bests
  are spotted calmly, a warm-up ramp can be inserted before heavy sets, and the
  summary suggests the next step ("+1 kg", "try the harder variant").
- Performance values: enter what you can do per exercise ("+20 kg × 5",
  "32 kg for 10 s on 20 mm, right hand", "12 pull-ups", "45 s hollow hold") or
  run a short test. Loads are then planned from them – loaded reps with two in
  reserve, max hangs at about 90 %, repeaters at about 65 % of the 10-second
  maximum – and a logged set that proves more raises the value automatically;
  the first session with an exercise sets a starting value. Block lifts and
  pick-ups without any value start with a careful estimated load (from a max
  hang or pick-up value, else body weight and grade) instead of 0 kg; that
  first session feels its way from 85 % of the guess, and each set's reserve
  answer moves the next sets by about 10 % – up past the guess or down. The
  warm-up fits what follows: the general warm-up is chosen for the session's
  body parts, the hangboard ramp only comes before hangboard work, and the
  first finger, pull, push and leg exercise starts with lighter sets of
  itself (a 50/70/85 % ramp, or one set at half the reps or time). Starting
  another training while one is open asks whether to continue it or end it.
  The equipment tells one pick-up block from a second one (or an edge for both
  hands): most lifting edges take one hand, so one block gets one-arm lifts,
  and two-arm lifts show what goes on each block ("19 kg per block").
- Places: home, gym, travelling or your own – each with what is there. One is
  the default; Today's training suggests at the default place and offers the
  others for the day ("At: Home ▾"), and the exercises follow that place's
  equipment. With a single place there is nothing to pick.
- Quick start: the first visit to Training or Nutrition asks the basics once
  (body weight, height, birth year, sex; climbing grade, years of climbing,
  equipment) – all optional, "Later" puts it off; the longer coach setup
  stays a step of Today's checklist.
- Exercise pictograms: every exercise row and the player show the movement
  – hanging on a hangboard or bar, pull-up, block lift, push-up, squat,
  hollow body, climbing on a wall … – with its equipment on a tile in its
  category's colour, instead of a body map shrunk to 48 dp.
- A simple training area: four tabs – Today, Training (workouts and exercises),
  Nutrition and Progress (statistics, body, weekly review, start values). Today
  shows what to do at least ("Set up in 3 steps": goal and week, equipment, body
  weight), today's training with a one-line check-in, and "Your day" tiles that
  log climbing, weight, food and water with one tap. Today's training is the
  big card at the top with one start button; reasons, evidence and confidence
  sit behind "Why?", and the check-in is one line until you open it. Whenever something is
  missing, it is asked right there – a hint never sends you looking for it in
  the settings. The training settings are an overview with the current value of
  each topic; Settings → "Training & nutrition" opens them too. Settings in Training and Nutrition save themselves – a typed
  value once typing pauses, a tap at once – without save buttons; the weight
  goal and the equipment sheet keep every change and only close with "Done".
- Stats: training days and minutes per week (board and off-board), a calendar
  heatmap, load per structure, personal bests, body weight and strength to
  weight; per exercise a chart of the estimated maximum over time (left and
  right separately), volume per session, all sessions and bests.
- Own standard workouts: create and edit them (exercises from a picker with
  favourites first), copy and adapt starter routines, and a standard week that
  assigns workouts, board sessions or rest to weekdays. Favourites sit at the
  top of the library; "add to workout" works from every exercise.
- A suggestion for today, built for climbers: from the week
  plan, the check-in, injuries, finger load of the last two days, equipment,
  favourites, performance values and the preferred duration, with the reasons
  shown; start it, ask for another one, adapt it or save it as a workout.
- Coach setup, a step of Today's checklist: four optional cards (goal, week, climbing
  and experience, what suits you), prefilled from your board logbook and your
  profile; start values are learned during training, estimated in two
  questions, or measured in a guided test; a week plan proposed from your real
  rhythm.
- Suggestions use all your data: every climbing day is rated against your own
  level (light, volume, hard, limit) and sets the recovery; finger, skin and
  shoulder load over the last 7 vs 28 days; guardrails for young climbers,
  beginners and masters; your focus, finger-training preference, style and
  goal; what you liked, skipped or never want to see; training blocks with an
  intro, build and deload week and a taper before a trip or competition.
  Set prescriptions follow today's check-in, and the summary flags stalls,
  declines and "too easy/too hard twice" with a swap to the next variant.
- Climbing outside the board app (gym, rock, another board) can be logged in
  a few taps and counts everywhere.
- Climber profile: grade vs finger strength and grade vs pull strength next to
  an orientation band, your own path over time, working grade and finger
  strength on one timeline with their correlation, flash-to-max gap, load per
  structure and your bottlenecks.
- Board days: "create board session" opens the playlist generator preset for
  the block and your focus.
- Weekly volume plan per area (fingers, pull, push, legs, core, antagonists,
  mobility); board days count; the daily suggestion fills what the week still
  needs. Each area follows its recommended range or a target of your own
  (tap the area; 0 switches it off). A "this week" view shows planned, done and missed days.
- During training the next sets follow the last one: missed reps or no
  reserve make them lighter, a big reserve heavier; "let go" in a hang records
  the time actually held. "It hurts" swaps, lightens or ends the exercise.
- Your word wins: a load changed during a training carries over to the
  remaining sets, a done set opens again for a correction, and the next
  set's load can be changed during the rest. A load written into a workout wins over
  the plan. Workouts and exercises can be typed ("pull-ups 5×5 +20 kg, plank
  3×60 s"); unknown names become own exercises. Own exercises and performance
  values can be deleted, and a value can be entered as working sets ("5×5 at
  +20 kg") instead of a maximum.
- Today asks first how strong you feel and whether anything hurts; what hurts
  is spared today without becoming an injury. "Another suggestion" picks the
  kind of training, the place on the card changes for the day (also "no
  equipment"), and the time on the card sets today's duration: shorter cuts
  sets and exercises, longer adds exercises of the same kind (eight at most),
  then sets – never more finger load,
  and a deload week keeps its fewer sets.
- Favourite exercises are chosen right next to "routine or variety" in the
  coach setup: with a routine they are in almost every suggestion they fit,
  with variety they come back regularly. The suggestion card stars them.
- Well-known exercises first: the coach starts with exercises everyone knows and brings in more unusual
  ones with experience, with at most one exercise new to you per training (two with "Open to unusual
  exercises"). Today's card marks such an
  exercise "New to you" with its steps one tap away, and the player opens with its steps the first time.
  "Don't know it" in the swap sheet puts an exercise you know in its place without counting against it.
  "Exercise choice" in the coach setup and the training settings: "Mostly classics", "Balanced" (the
  default) or "Open to unusual exercises".
- Today's card lists every exercise with its sets ("3 × 8"), the whole list
  one tap away, and a tap on an exercise swaps it: its easier and harder
  variant and the best other exercises of the same kind – through the same
  checks as the suggestion (equipment of today's place, what hurts, injuries,
  guardrails, never more finger work) –, "leave out today" or "never suggest".
  An easier and an equally hard exercise come first, each marked easier or
  harder, and a swap changes only that exercise today.
- The coach learns from what you change, and shows it: a swap counts for the
  exercise you picked and against the one you replaced (also when swapping to
  the easier or harder variant during a training); a kind of training or a
  duration you chose on two days of the same weekday becomes that weekday's
  suggestion ("As usual on Monday: pull & push") on days without a week-plan
  entry – the chips change it at once, safety rules still decide first; and a
  load you lowered during a training is the planned load next time ("Next time
  with your loads" in the summary), kept as a performance value from your
  training that a stronger set raises again and that goes with its training.
  Settings → "What the coach learned" lists all of it – your real training
  length (to take over), your weekdays, exercises suggested more often and
  less often, your own loads, never suggest – with "Forget" per item and
  "Forget everything"; "Why?" links to it, and the player says "Your load
  from last time" when a lowered load is planned.
- In a training the shown exercise can be swapped (the same alternatives as
  on Today's card, while none of its sets is done; the new one keeps the
  sets) or skipped. A load changed on one set carries over to the next sets,
  and the rest timer ends with the training.
- Suggestions fit your level from the start: the grade and the years of
  climbing from the quick start set it (a 7a boulderer with years of climbing
  gets max hangs, not assisted hangs), the novice and youth guardrails stay.
  First dumbbell, kettlebell and barbell lifts start at a light share of body
  weight instead of 0 kg, and the reserve you answer after a first set counts
  for its value.
- The training is one page per exercise with all its sets: done sets say
  what was done against the target (8/8 ✓, 6/8 ↓, 10/8 ↑) and open for a
  correction; the set that is due holds the load and a row of results – one
  tap logs "as planned", one tap logs "6 instead of 8"; planned sets can be
  done in any order. The rest is a bar on the same page (the next set can be
  changed during it, the reserve question sits on the set just done), "+ set"
  and "end exercise" (with Undo) are one tap each, a strip moves between
  exercises without counting a skip, and the end page asks how hard it was.
  Free trainings open in the same view; the separate list view is gone.
- Circuit training: one set of each exercise in turn, round after round. A
  "Circuit" chip on Today's card turns the suggestion's pull, push, prehab,
  core and leg work into a circuit (finger and power work stay before it),
  with short rests between exercises, a longer one after each round, and
  rounds that fill the chosen time; the workout editor joins exercises into
  circuits. In the training a circuit is one page with its rounds ("Next:
  push-ups", "Rest after round 1", "+ round", "end circuit").
- The coach learns from what you change without overfitting: following a
  suggestion counts as no preference (so the coach does not suggest its own
  picks over and over), choosing an exercise does; an exercise you turn down
  rests for 3 days, after repeated rejections 10 or 21 days, and gets no
  "not done for a while" bonus while it is disliked – then the coach may
  suggest it again ("What the coach learned" shows "resting until …"). Today's
  choices survive a restart of the app, and a deleted training takes what was
  learned from it along. Without a saved grade the board logbook's grade sets
  the level.
- Every decision can be taken back in one tap, and a decision taken back
  teaches the coach nothing: a swap, "leave out today" and "never suggest"
  on Today's card, skipping or removing an exercise in the training, "as
  planned", "lighter week" and "swap in your workouts" in the summary, a
  pain stop saved as an injury, a deleted climbing day. The third time the same exercise is turned
  down, the card asks once "stop suggesting it?".
- "Suggest it like this from now on?" after a training: when exercises of
  today's suggestion were swapped or left out (on the card or in the
  training), the summary asks once in one line ("2 exercises swapped –
  suggest it like this from now on?"). "Yes" makes each chosen exercise the
  first pick of its slot and rests the replaced one until the end of the
  training block, three weeks at least – through every safety rule, with
  Undo, and listed under "What the coach learned" with "Forget"; "Only
  today" changes nothing beyond the usual light learning.
- "Lighter" or "harder" chosen on two days within three weeks for the same
  kind of training: the card asks once "one step easier from now on?" (or
  more demanding). "Yes" keeps the step for that kind – today's chips still
  move one step from there – with Undo, listed under "What the coach
  learned" with "Forget"; "No" is not asked again for three weeks. "Back to
  normal" on the chip survives a restart too.
- The weekly targets show where exercises are left out or edited, as a hint
  and never a lock: "leave out today" on the card and removing or skipping
  an exercise in the training say "Pulling this week: 4/6 sets", and the
  workout editor shows per area where the week stands and what the workout
  adds ("· this workout +6").
- When the board logbook shows a working grade clearly above the saved one
  (one sub-grade at least), Today asks once "Your logbook shows 7a – take it
  over as your grade?"; "Yes" saves it with Undo, "No" is not asked again
  for that grade (a higher one asks again).
- Today's form is visible and overridable: when the check-in or hard
  climbing earlier today takes a set off or lowers a load, the card shows
  the sets the training will plan and the training page says why ("day form
  (sleep): one set less · load −5 %") with "as planned"; a session already
  shortened for little sleep is not trimmed twice.
- The coach looks ahead and stays consistent: no finger focus the day
  before a board day or a usual climbing day (finger work you choose still
  runs, with the hint); after a volume day the next day is no finger day
  either; a planned or chosen board day while the fingers recover becomes a
  light board session that says why; "easier"/"harder" also change your own
  planned workout and a board day; alternatives in the training know what
  the card knows (what you like, what you turned down lately).
- Training, climbing and nutrition stay in step: a climbing day entered on
  the tile, a Health Connect sync, a board session or a finished training
  update Today's tile, the suggestion and the nutrition targets at once; a
  watch session during a board session is not counted twice ("count anyway"
  is one tap); a planned training sets today's targets from the morning
  ("training day (planned: board 60 min)"), and the evening before a hard
  day the carb info says so. The training summary shows when max finger work
  is fine again and what today's food still needs, with "log food".
- Nutrition: macro targets fit the calorie target – on hard days in a
  deficit the deficit gets smaller so the carbohydrates fit, and the plan
  says the real weekly pace; under 18 the energy card says adult thresholds
  do not fit; the low-carb warning counts complete days only and names its
  numbers; own targets outside the plausible range say why at the field.
- Pain in the training says when it pauses climbing before it is saved, and
  the swap spares what today's check-in says hurts.
- Nutrition: "Log again" in the add sheet offers what the chosen meal usually
  holds, with its usual amount – also quick entries and described meals – in
  one tap, and a saved food's amount starts where it was last time.
- Nutrition: the add sheet stays open while you log a meal – each food is
  confirmed on top with what the meal holds now, "Undo" and "Done", and
  "Cancel" at the amount comes back to your search. A meal of several foods is
  saved as a dish once ("Saved as a dish: …" instead of a second dish of the
  same name; a name another dish has replaces that dish), and dishes stand
  first in the add sheet under "My dishes", logged with one tap – a dish reads
  "1 portion (200 g)" in its row, in the confirmation and in the day's list. One word for
  it: dish. Lines show energy, carbohydrates, protein and fat in the order of
  the rings; a food's actions sit behind "⋮"; a new food asks for its amount
  at once; an ingredient's amount is changed by a tap. The day's label names
  the load, not the hardness: "Demanding day" in place of "Hard training day",
  which also stood over a long volume day.
- Back after a break (10+ days or illness): one or two shorter weeks without
  maximal finger load, automatically; after a finger injury you marked as
  over, the fingers stay below their limit for four weeks.
- Training reminders on planned days; a body map and grip pictograms for every
  exercise; a reward screen with new bests after each training.
- Optional Health Connect link (Android 9 and newer; on Android 9–13 with the
  Health Connect app), one card in the training settings with a switch per
  direction: read last night's sleep as a check-in hint and climbing sessions
  as climbing days, and send logged meals and water to Health Connect.
  Nothing is uploaded. Experimental Tindeq Progressor support with live force
  and a max-pull test.
- Injury mode: note an injury with region, side and pain, and exercises that
  load it are hidden or marked, wall climbing can be paused, and one-sided work
  stays available for the healthy side – e.g. one-arm pick-ups on the right
  hand plus bar pull-ups while a left finger is injured. Suggestions leave such
  exercises out; when you add one yourself or start your own workout with one,
  the app warns and offers "Add anyway". A past injury can be opened again or
  deleted with its comeback diary, and a deletion has Undo.
- Comeback plan after an injury: a training aid, not a medical device, for
  building load back up together with your doctor or physio – not a substitute
  for seeing a doctor.
  Enter what you were told (onset, pop, swelling, warning signs, what was
  checked, the finding) and pick the stage you agreed on; the plan shows the
  usual stages for fingers, shoulder, elbow, wrist, ankle, knee, hamstring and
  back with their sources, your pain rule, sessions for the injured and the
  other side, a diary with a 14-day chart and a summary to share at the
  appointment. Warning signs point you to a check (112 in an emergency); the
  stage changes only when you tap. CruxCoach does not diagnose and does not
  decide when an injury is over. Injuries, their pauses and the comeback diary
  stay on this phone and go into an export or the encrypted backup only when
  you switch them on.
- Optional morning check-in (sleep, energy, skin, fingers, ill) that only ever
  makes the day gentler and names the deciding reason; illness, injury and
  holiday pauses; a weekly consistency streak in which rest days never count
  against you; a weekly review with bests, load per structure, trends and
  nutrition (logged days, protein and carbohydrate against the targets of the
  week's training, iron, calcium and vitamin D).
- Body tracking: back-dated entries, one value per day, a smoothed
  trend weight instead of noisy daily numbers, circumferences, ape index,
  strength-to-weight progress, and a "hide numbers" mode. Body stats from older
  versions are taken over automatically. A "measurement round" enters weight,
  body fat and circumferences for one date in one go; optional, calm reminders
  for weighing (chosen weekdays and time) and a monthly measurement round.
- Import from Waistline: its JSON database backup and its CSV diary export
  (any language, comma or dot decimals, kg/lb/st, cm/in), with a preview,
  keep-or-overwrite for existing days and a day/month choice when dates are
  ambiguous.
- Nutrition, a tab next to training under one main-menu entry "Training & nutrition": protein by body weight and carbohydrate
  targets that follow the training day – board sessions and logged climbing
  days count automatically, a light day less than a limit session – and a fat
  target that fills the energy left, kept within 20–35 % of it (1 g per kg
  without an energy target); energy, carbohydrate, protein and fat each have
  a ring, in that order, and every target – energy, carbohydrate, protein, fat,
  water – can follow the recommendation or be set by hand (in the settings, at
  its ring, in the energy sheet; a low own calorie target is warned about with
  its numbers),
  plus water, quick entries, own foods, favourites and "same as yesterday".
  Every value is in the open: an energy ring shows what you ate against your
  estimated need (resting energy, everyday life and the day's training, each
  shown), and while losing weight against a calorie target from your pace and
  optional target weight. Nothing is locked; an energy card warns with the
  numbers behind it – low BMI, loss faster than 1 % a week, a pace above 1 %,
  a calorie target more than 25 % under the need or under resting energy,
  logged days far under the need, very low carbohydrate on training days – and
  points to professional help, the same card in Today, Nutrition, Body and the
  weekly review. No red "over" states, no good or bad foods. It is
  always on; a card explains the guard rails once on the first visit. Every
  entry, meal and day shows protein, carbohydrate, fat and calories (calories
  can be hidden; without logged kcal they are estimated from the macros, "≈").
- Food photos: photograph a meal, and a model running only on the
  phone lists the foods with estimated grams. Nutrients come from the German
  food database BLS 4.0 (Max Rubner-Institut, CC BY 4.0, bundled offline);
  every line can be checked, changed, searched or dropped before it is
  logged, and water counts as drinking. Food names are matched with synonyms,
  so "Nudeln" finds pasta (BLS: "Teigwaren") and "eggplant" finds aubergine.
- Logging without a photo: "Find food" searches your own foods and the 7,140
  BLS foods offline on every phone, and "Describe" turns a sentence such as
  "2 slices of wholemeal bread with cheese and a glass of orange juice" into
  the same checkable list – instantly, with the AI model as an optional
  second opinion where it is installed.
- Packaged products: "Find food" also searches 680,000 products from Open Food
  Facts sold in German- and English-speaking countries, and its barcode button
  scans a product – both answered on the phone, nothing is sent. Products
  from your language region come first.
- US units: Settings → Units next to the language (metric or US, chosen from
  the phone's region on a first start; the same setting as in the training
  settings). Loads and body weight are then in lb, lengths in in, food in oz,
  water and drinks in fl oz – also on Today –, drinks can be logged in cups,
  and a new food takes the per-portion values of a US label. Everything is
  stored metric.
- Logged foods can be changed: tap an entry to fix its amount or meal.
- Recipes: put a dish together from any foods, split it into portions
  (optionally by the cooked weight) and log it by the portion.
- US foods: "Find food" also lists 7,793 generic foods from USDA FoodData
  Central with their cup weights, so a cup of oats or rice is logged right.
- Iron, calcium and vitamin D: a weekly estimate from your log next to the
  EFSA reference values – information, not a diagnosis.
- The product database is prepared in the background, and Settings → Delete
  shows and frees the space it and the photo model take. The model (Qwen3.5 2B, or 4B on
  phones with 8 GB) is downloaded once on request and checked against its
  hash; the photo never leaves the device. On phones with too little memory
  or an older processor the button stays greyed out and says why.
- Training, body and nutrition data live in a separate encrypted database per
  account and are included in the cloud backup and the manual export –
  injuries, illness and injury pauses and the comeback diary only when you
  switch them on. When that
  database cannot be read, the logbook still exports and restores, and the
  message says what is missing; a backup from a newer version restores too,
  without the values this version does not know.
- Plan days: today and the next two weeks, one tap per day – rest day, a
  climbing day (gym bouldering, gym rope, rock or other; easy, volume, hard or
  limit), a board session, a training, or swap two days. A change holds for
  that date only; the standard week stays. The coach fits the free days around
  the climbing: no finger training before a hard day, legs and core before a
  limit day, recovery after it, and it says so in the planner. A day left open
  shows what the coach proposes for it, planned around your own days, and the
  coach's proposal for the next seven days stands above them. Two hard days in
  a row or finger training before one are pointed out, nothing is locked. A
  training that gives way is offered the next free day that fits it. "Rest day
  today" sits in "Another suggestion", with Undo. On a planned climbing day
  Today shows its warm-up and a short block for afterwards, and the nutrition
  targets count the climbing.
- The coach notices the usual workout: one of your own workouts done on two
  of the same weekday (or in three of the last four trainings) becomes that
  day's suggestion – as you do it, each exercise with its next step – on days
  the plan leaves free; a choice made today still wins. On a weekday the
  standard week leaves empty it offers once to put the workout there ("No
  thanks" holds for six weeks), and the learned page lists usual workouts with
  "Forget". A usual workout started from Today stays recognisable. Variety 0
  means no pull towards new exercises at all.
- Typed workouts are read as free text: several exercises per line or in
  sentences ("Klimmzüge 5x5 +20 kg Liegestütze 3x15, dann Plank 3x60 s"),
  numbers before or after the name, "and"/"then"/"je" lists, "left and right",
  dumbbell pairs ("2x16 kg"), labels ("Bauch: …") and warm-ups written in a
  sentence. Circuits can be written freely – "Zirkel 3 Runden: …", "3 Runden:"
  over a list, "… als Zirkel", "5 rounds of …", "3x ( … )", "im Wechsel mit",
  "Supersatz" – with their rests ("between exercises", "after each round", a
  "Pause 90 s" line under the list); the preview shows them grouped. Typos
  matter little (double letters, ck/k, swapped letters), and a weak name is
  not matched just because the numbers fit. The catalogue gained sit-ups
  with and without weight, incline dumbbell press, single-arm lat pulldown,
  seated cable row, triceps pushdown and reverse flys. Long texts stay
  smooth.
- The review after a photo or a typed meal corrects amounts in one tap:
  ×½, ×¾, ×1¼ and ×1½ for any food, whole pieces (−1 / +1, "≈ 2 pcs, 120 g
  each") for foods people count – the photo model is about a quarter off per
  food, measured on a benchmark. A food the table lacks can be chosen
  from the product database in the review (protein powders, bars, branded
  foods); an unmatched line starts that search with its own name.
- Typed meals need few format rules: "2 eier 1 banane 200ml milch" or
  "Banane Apfel Birne" are split into their foods without commas, "1/2",
  "eine halbe" and "2 x" are understood, "Käsebrot" becomes bread and cheese,
  and what goes into a coffee or onto bread gets a realistic amount (a splash
  of milk, a spoon of sugar or honey, 10 g of oil). Plain
  words find the plain food (bananas, berries, cucumber, cake, sugar); protein
  shakes and bars, which the food table does not have, are left unmatched
  rather than matched to protein bread.
- Foods people count – a banana, an apple, an egg, a roll – offer pieces
  next to grams when picked from the food database ("1 piece (120 g)"),
  also when they were saved to my foods before; grams stay one tap away.
- After a first set the training says "Starting value learned" and names
  maxima in words ("max. 1 rep at +35 kg", "10 s at 74 kg").
- Performance values are hard to throw off: one set raises a value by at
  most 10 % (a second set of the same training that shows as much confirms
  more), so a typo such as "50 reps" does not jump the next plan; a quick
  self-estimate is replaced by the best set of the first training with the
  exercise, also when that is lower; and on holds the seconds answered as
  "how many more?" count as time held. Loads planned from an existing value
  do not change.
- LED effects for the Kilter Board, contributed by Dapeebb (PR #21): the
  holds of the lit climb can pulse, flash between the CruxCoach and Kilter
  colors, jump through the colors or travel through a rainbow. Choose one under
  Settings → Board & Bluetooth → LED effects or from a climb's menu; a change
  shows on the wall at once. "None", the default, keeps the normal colors. The
  two strobes change color at most three times a second, ask once before their
  first use and ask again while Android's "Remove animations" is on. What you
  send, route playback and hold
  cleaning always come first, automatic disconnect still releases the board on
  time, and an effect ends after 15 minutes on the same climb. For filming,
  "Keep running in other apps" (off by default) keeps it going while another
  app is open, with a notification to stop it.
- PaintBox, contributed by Hugie (PR #77): paint pictures on your board with
  its LEDs, every hold a pixel. In Settings, under Extras: pick a color, tap or
  swipe holds on and off, undo and redo, and save named pictures on the phone.
  Send a picture once, or turn on live painting and the board follows every
  stroke; it pauses when the connection drops, in the background and on a
  board change. A photo from the phone can become hold colors: it is fitted to
  the board and settled on the holds, so that a logo comes out even and, if
  it mirrors, mirrored; drag, zoom and turn it, and Snap to holds settles it
  again. Each hold takes the color that covers most of it, thin lines become
  unbroken chains of holds, a glow is left out, and the photo's background
  stays dark, found at its edge or tapped by you. The pipette takes the color
  of a painted hold as the brush color, also a color a photo brought that the
  color sheet does not name.
  Kilter and the other Aurora boards
  take every color within their power limits, MoonBoard green, blue and red,
  Quantum four colors with up to 92 LEDs each; Shiny Wall is not supported yet.
- A climb's page counts your logs on its two logging buttons: "Try (4)" and
  "Top (2)" are your tries and tops of this climb over all days and angles.
  The try that topped counts as the top.
- Sorted at random, the button above the climb list reads "Shuffle again" and
  deals a new order (in every other sort it stays "Random" and opens one climb
  by chance, now with a dice). The same button stands in the filter where the
  other sorts have their direction. Asked for in the developer chat.

### Fixed
- The app no longer crashes when a relay sends one more event after a one-shot query
  has finished (the notification check, the backup lookup and loading a profile). The
  late event is dropped (crash report from 0.2.4; fixed in #57, missing from this list
  until after the release).
- An exercise's record "estimated max" counts the reps you had in reserve, as
  your strength value does: the same set no longer reads "2 × 3.1 kg" in one
  place and "2 × 3 kg" in the other.
- With the largest font a climb's page shows the ascent count in thousands
  ("106k") instead of cutting the number off.
- Sharing the board ("Share with board apps"): a climb the sharing phone lights
  itself no longer cuts off the phones connected through it. Each of its own
  sends stopped the sharing for a moment; the others lost the board, and until
  they were back the sharing phone lit every climb it swiped to, also with
  "Multiple connections" set to "Tap to send".
- Board picker: choosing the board that is already chosen from the list no
  longer clears the size or version below it; "Confirm" went grey until the
  size was tapped again.
- Main menu: during an unfinished guided tour, a tap beside the open menu or
  a swipe closes it again; only Back or a menu entry did.
- Logbook: the day headings write the date in the app language ("Thu, Dec
  17, 2026"); they were German in English too.
- Year in review: the note on the share sheet no longer says the image
  carries "nothing else" than your numbers; it names what the switches below
  it add (your name, problem names, the exact days of your climbs).
- Weekly review: a week without a weigh-in no longer reads "Trend weight:
  0 kg this week"; the line is left out.
- Injuries: the pause rows write their dates like the injury card above
  ("09.11.2026", "Nov 9, 2026"), not as "2026-11-09".
- Tapping a screen's back arrow several times in a row no longer ends on a
  black screen that only closing the app got rid of. The arrow now stops at
  the first screen, as the system's Back always did.
- The hang timer's spoken countdown can find the phone's text-to-speech engine
  on Android 11 and newer: the app now declares that it looks for one. Without
  an engine the timer still beeps and vibrates; no engine is required.
- Settings → Board catalogues no longer shows loaded catalogues as "not loaded"
  with a download button for the first seconds after opening; the boards show a
  small loading sign until their counts are read.
- The Kilter Homewall 10x12 picture shows the real holds; it showed grey
  placeholder discs at 24 positions on the lower rows.
- Training: exercises you type into a training that an injury rules out are no
  longer only reported as left out; the message offers "Add anyway", as when you
  pick such an exercise from the catalogue.
- MoonBoard: hold cleaning with many holds shows them in sections, as many as the
  LED box takes at once (about 40 to 52). A MoonBoard box showed a single LED for a
  frame of more than 52; the app no longer sends a frame that big to it, and a climb
  that needs more LEDs says so instead.
- Training: "Why this suggestion?" no longer says fingers have the most left to do
  this week when their week is already met (for example during an injury that
  pauses climbing); it names the area that is behind, or says the fingers have
  had their sessions, or that the week plans no finger training.
- A phone that never touched nearby sharing now asks "Release connection?" when
  someone nearby wants the board, instead of rejecting every request. The sharing
  text already said that nearby users can ask.
- Logbook statistics: with the hold heatmap on "All Climbs" (or start, hand, foot
  or finish holds), every period or board tap read every climb of the board again,
  several reads at a time, until the app ran out of memory and closed. The heat is
  now read once per mode and board, one read at a time.
- Logbook statistics: the "All Climbs" heatmap (and start, hand, foot and finish
  holds) took minutes on a phone and said "No data" meanwhile. The climbs are now
  read one by one and their holds counted without holding them all in memory, and
  the card shows "Counting the holds…" until the heat is there.
- Quantum boards are marked experimental where you pick or connect one: they
  are not yet tested on a real Quantum board. A climb now lights as an ordinary
  player route, one route in one colour for as long as the board's own auto-off
  time (31 minutes if it names none), instead of a route that stays on until
  removed. The board's answer counts: a route it takes is sent, a refusal (colour
  or hold taken, board full) shows its reason. A route the board takes but does
  not list stays in the layer rack as "sent; the board does not list it" until
  its time is over, and removing it always turns it off. PaintBox lights every
  colour of a picture. A board whose grid size or answers differ slightly from
  what the app expects is no longer refused.
- After a catalogue import the app frees the temporary database file at once. A Tension
  import left about 180 MB in it until the next write, on a phone with little space left.
- Encrypted backups have more than one storage server again. `cdn.hzrd149.com`, one of
  the two servers up to 0.2.4, stopped taking uploads on 10 November 2026. Backups
  and profile pictures now go to `nostr.download`,
  `blossom.data.haus` and `blossom.yakihonne.com`. A backup that an earlier version
  stored on the old server is still found when you restore, and it is deleted there
  when a newer backup replaces it or when you delete your backup from the servers.
- Your phone no longer keeps the name "CruxCoach…" in your car or headphones after
  sharing a board with other apps. The phone carries that name only while sharing runs
  on a connected board; when either ends, for whatever reason, its own Bluetooth name
  comes back at once. If CruxCoach crashed, was ended by the system or was updated, or
  the phone restarted while sharing, the name now comes back on its own – right after the restart
  or update, at the next Bluetooth connection, or the next time CruxCoach starts –
  instead of only when you open CruxCoach again. The phone's own name can no longer be
  lost when sharing fails to start, or when two CruxCoach apps are installed. Swiping
  CruxCoach away from the recent apps now ends sharing, and so does connecting the phone
  to a car (car audio or hands-free; headphones and speakers do not): the sharing card
  then says "Sharing stopped: your phone connected to a car" and sharing does not start
  again on its own while the car stays connected. Settings → Sharing nearby says
  that the phone is called "CruxCoach…" over Bluetooth while sharing; if its name has
  not come back yet, it offers "Restore name now". When CruxCoach does not know the
  earlier name, it suggests the device name from the phone settings, lets you change
  it, and renames the phone only once you confirm.
- Catalogue updates no longer wait 15 seconds per board when one Nostr relay accepts the
  connection but never answers. Once two relays have sent the catalogue's signed manifest,
  the others get two more seconds, then the update goes on with the newest manifest it has.
- Training: every weight field now says what the number means, on every screen, in
  English and German, kg and lb. The labels read "Weight per dumbbell", "Dumbbell weight",
  "Total incl. bar", "Total incl. block", "Total, both hands", "Weight on the stack" and
  "Added weight", and values read the way you enter them: "2 × 16 kg", "+12 kg",
  "15 kg assisted". Dumbbells are logged per dumbbell. Volume, % body weight, the
  estimated one-rep max and records count both dumbbells of a pair, so a set of 2 × 16 kg
  no longer counts as 16 kg; older dumbbell sets are read the same way. Exercise steps
  say what to log, one-sided exercises show "Sets per side" in the workout editor, and
  your own dumbbell or kettlebell exercises can use one or two. In typed workouts,
  "2x16 kg" is 16 kg per dumbbell on dumbbell work, +32 kg added on body-weight work
  and 32 kg in total on a two-arm pick-up.
- A tap on a slider with marks no longer lands one mark low: the injury pain could show and
  save 3 with the thumb on 4. This applies to every slider with marks, among them pain, the board
  filter's grade range and the climb editor's grade.
- Training: a suggested training no longer plans more of an area than the week still allows. One
  legs-and-core day could hold 16 leg sets against a weekly maximum of 10, and the short block after
  climbing could add antagonist sets on every climbing day. In a week with no room left for that kind of
  work, the coach suggests an easy 20-minute mobility session instead of a few sets. Found by a new
  simulation that runs synthetic athletes through the training logic for months.
- Training: new users who climb regularly no longer see "finger load rising" in their first four weeks.
  The 28-day normal now counts from the first logged day once 14 days are logged; until then the careful
  start (no max finger work) stays.
- Training: deleting an injury ends its injury pause when no other injury is open, as
  "It's over" does. A pause that started the same day goes away entirely. Undo brings the
  pause back.
- Training: once the week's training days (climbing included) are used up, Today suggests mobility or
  rest. "Train anyway" on that card gives the training Today would have suggested without the day limit,
  for the rest of the day. The short daily sessions of a comeback plan do not use up a day.
- Training: after a training in which every work set of a strength exercise was answered "3+", the next
  one plans at least two weight steps more, so a start that was too light catches up. Not for finger work,
  and not during an injury, the return after a break, a comeback plan or for climbers under 18 or in their
  first year. Below 10 kg a load rises by at most one step per training.
- Training: the weekly plan counts the climbing still planned this week. A training early in the week
  leaves room for the pull and core work of the climbing days ahead, and says so. When the week has no
  room left for pull and push but legs or core are still short, Today suggests legs and core instead of
  mobility, and the other way round. Without a hangboard, pick-up block or board, the finger goal is at
  most your climbing days a week, and push and legs count only the training days without climbing.
- Training: around an injury of one arm or leg, a one-sided exercise that also loads the other side (an
  archer push-up or pull-up, an assisted one-arm pull-up or hang, a kneeling stretch for an injured knee,
  lunges and split squats) is no longer offered for the healthy side only while the injury rules it out.
- Comeback plan: the weekly look back reads the seven days before it and that morning. It offers the
  next stage only after the stage's sessions on at least three days (or on as many as the stage plans,
  when that is fewer) and while the week's middle morning pain is within the stage's rule, and says
  which of the two is missing. A week without a morning value asks for this morning's pain first;
  skipped, the stage stays. A rise of 1 in morning pain that stays within the rule is no longer a
  warning, and a painful week at the first stage proposes repeating it instead of "not enough entries".
- Comeback plan: a strength session starts from the last strength session's loads, no longer from the
  light tendon holds done earlier the same day (and the other way round).
- Injuries: pain on the injury card and in the training's pain sheet now goes from 0 to 10, like the
  comeback diary, instead of stopping at 9. Pain you saved before keeps its number.
- "Privacy notice" and "Source code" in Settings → About no longer close the app on a
  phone without a browser; a short message says that no app can open the link. The
  community links do the same.
- "Request account data from Moon" in the MoonBoard import no longer closes the app on
  a phone without an email app; a message says so, and the screen names the address to
  send the copied request to.
- Orange and status colours are easier to read, above all in the light theme: orange and
  green, yellow or red labels, chips and banners, buttons on coloured cards and secondary
  text now stand out clearly from what they sit on.
- Appearance & language no longer jumps when the unit choice appears a moment after the
  page opens, so a tap meant for the next row no longer lands on a unit.
- The hold search in German counts "Griffe" and "Boulder", like the rest of the app, and one
  hold or one climb is no longer counted in the plural ("1 hold → 12 climbs").
- "Share with board apps" in the connection sheet is off until you share for the first time.
  It showed on with "Starts as soon as a board is connected." although sharing starts by
  itself only after that first time. Until then, Settings → Sharing nearby says so under
  "Share the board with other apps".
- At the largest font, the data export's "None", the LED colour choice, the board picker's
  title and the unread count in "Bugs and feature requests" no longer break into single
  letters or get cut off.
- English texts use sentence case and one spelling (catalogue, favourites, colour, Wi-Fi);
  the statistics say "Tries" throughout. The German export list says "Begehungen",
  "Boulderlisten" and "Entwürfe", and "Über CruxCoach" no longer has an English line.
- Messages can be copied: in announcements, the developer chat, the threads of bug reports
  and feature requests, the report lists and the crash report, press and hold a text to
  select it, with Copy and Select all. Web links in it (http and https) open in the browser.
  A tap on a card still opens it or marks an announcement read.
- The default relays use nostr.mom and purplerelay.com instead of
  nostr-pub.wellorder.net and nostr.oxtr.dev, which no longer answer; messages to and from
  the developer and bug and crash reports had only two working relays left. The saved relay
  list swaps them too; relays from your own relay list stay as they are.
- A crash report is cut to fit one message (about 12 KB; the start and the end of the
  stack trace stay), so it reaches every relay: relay.primal.net refuses larger messages,
  and a very large report could not be sent at all.
- "Stop sharing" in the sharing notification now holds while the board stays connected. With
  sharing that starts by itself, the next climb you sent started it again; now the next
  connection does, as before. Until then the sharing card says so and offers "Share again".

## [0.2.4] - 2026-10-25

### Added
- Settings → Kilter: "Show entries" lists every entry Kilter did not take, with
  climb, angle, date and reason, and sends the list as a bug report in one tap.
- “Clean holds” in the logbook menu lights the holds of the problems logged
  today on this phone, sends and attempts, that fit the connected Kilter/Aurora
  board or MoonBoard, worked out like sending each climb (frames, mirroring,
  the board size's LED map). Sending a problem without logging it does not
  count, so in a group everyone cleans their own logged problems in turn with
  their own phone. “Cleaned · reset collection” leaves only what is logged
  afterwards; that mark is kept per physical board and survives app restarts.
  Finish cleaning to restore the previous display; an active-mode button keeps
  the controls accessible.

### Changed
- The in-app updater's built-in fallback list now includes GitHub next to
  Codeberg, matching the published source list. A device that cannot reach
  cruxcoach.org or its mirror still checks both forges every release is
  published on.
- The board map is easier to read and to use. Every place shows the colour
  and letter of its board family (Kilter "K", MoonBoard "M", Tension "T", …),
  places with several families a pie of them, gym names appear from city zoom
  on, and the count bubbles are readable in light and dark. A floating search
  bar replaces the title bar; below it, "All boards" opens a list of all
  families with marker and count (the map's legend) and "Filters" shows how
  many filters are active.
- A sheet at the bottom lists the places in the visible part of the map,
  nearest to the centre first. Tapping a place shows name, place, its boards
  and the buttons for directions, website and phone; pulling it up shows per
  board size, angle range ("adjustable 0–70° in 5° steps"), setup and LEDs,
  the opening hours as the venue published them, and address and contact.
  Rows without data are left out instead of showing "—". The map stays usable
  while a place is open; a tap on the empty map or Back closes it.
- The map reopens where it was left; on the first visit it shows the boards of
  your country (from the timezone, without location permission) instead of
  the whole world. Rotating and tilting by accident is off, and the dark theme
  gets a dark map instead of a light grey one.
- "My location" on the board map shows where you are, frames you with the
  nearest boards and lists places by distance. The location permission is
  asked for only when you tap it; the position stays on the phone. It works
  without Google services too: every location source is asked at once, a
  recent position another app found answers at once, and the search goes on
  until a position arrives, Cancel ends it or the screen is left (it pauses
  while the app is in the background). A message appears only for a reason you
  can act on (no permission, location off, no location source), with a detail
  line of what was tried. Back from the location settings returns to the app.
- Finding your board via your gym no longer needs the gym's name: "Gyms near
  me" in the gym search (and "Find a gym near you" in the board dialog, in
  onboarding, the board browser, settings and the sync card) lists the closest
  gyms with their boards and distance. Before the gym data has synced, search
  and "near me" use the board map's bundled gym list, so they work on the
  first start too.
- A board the map cannot open directly — Tension, Grasshopper, Decoy, So iLL,
  Touchstone, Quantum, a MoonBoard of unknown variant — now has "Choose this
  board": it opens the gym search with that place already picked, and the
  chosen board goes straight to the board browser. The gym search also offers
  the Quantum models.

### Fixed
- Newer Kilter boards whose controller advertises only “Kilter Board”, without
  a serial number or API level, now appear in the Bluetooth search and connect.
  Before, the search kept spinning without ever listing them. Climbs reach these
  controllers in packets 100 ms apart, as in the Kilter app.
- A Bluetooth search that has found no board after 15 seconds explains what to
  check instead of only showing the spinner.
- Switching to another board (size, layout or brand) while connected now
  disconnects from the previous board, so a climb never lights the holds of the
  newly chosen board on the old wall. The Kilter app does the same.
- Turning Bluetooth off and on during a search no longer leaves the search
  spinning without results; it resumes once Bluetooth is back.
- When Android no longer asks for the Bluetooth permission, the board search
  offers to open the app settings instead of a button that does nothing.
- In a group session and after asking another climber to disconnect, CruxCoach
  connects to your remembered board, or to the only matching board in range,
  instead of whichever board advertised first — with two walls of one brand that
  could be the neighbouring wall.
- Boards that advertise no serial number are always written the way the Kilter
  app does it: acknowledged packets 100 ms apart.
- Hold cleaning on API-level-2 controllers lights at most 127 holds per section,
  in one packet, as the Kilter app sends them.
- A climb with more holds than an API-level-2 controller's power budget can show
  is refused instead of being reported as sent while the wall stays dark.
- Devices whose name merely contains "#" or "@" (a printer, a speaker) are no
  longer listed as Kilter boards.
- Switching boards while a catalogue import runs takes effect at once. Before,
  the browser kept showing the previous board until the import had finished,
  which could take minutes; its first database read waited behind the import.
- A confirmed catalogue download starts for every board family, for example a
  Tension board chosen from the map, not only for Kilter and MoonBoard.
- A board session no longer stays "paused" after a rest timer runs out
  (M-097, since 0.2.2); the time after the rest is counted as training again.
- Uploading the logbook to Kilter no longer stalls on one entry. Kilter refuses
  a bulk upload as a whole when a single row names a climb it does not know, and
  0.2.3 retried the same first 200 entries forever ("Kilter rejected the
  upload"). A refused request is now split until the row is alone; everything
  else uploads, and the row is held back until it is edited or the app is
  updated, instead of blocking the queue. A row is held back only with proof
  that Kilter takes uploads: another request accepted after it in the same run,
  the same climb refused with proof before, or three refusals hours apart. An
  outage, also one that begins halfway through an upload, holds nothing back.
- Logs of climbs Kilter keeps under a new id now reach Kilter. CruxCoach's
  catalogue still carries the old id of 793 Kilter climbs (455 it lists, 338
  Kilter no longer lists, typical of older logs such as an Aurora export; most
  moved to a new id in Kilter's migration of March 2026); Kilter refuses a log
  naming the old id. A bundled table of these climbs, matched by identical holds and name,
  sends such a log under the id Kilter lists, and falls back to the old one if
  Kilter refuses the new.
- Climbs keep the id Kilter stores for them. About a quarter of the legacy
  Kilter climbs have a lowercase id, and Kilter compares ids case-sensitively;
  0.2.3 uppercased every compact id, so every log of such a climb was refused.
  A bundled index of these ids, CruxCoach's own climbs and the spellings in the
  account's own logbook now decide the case; a dashed spelling of a legacy climb
  the board catalogue holds is sent compact, so it counts towards the climb's
  own statistics.
- Entries Kilter already has are not uploaded twice: an entry restored under a
  new uuid, or re-sent after a lost response, is recognised in Kilter's copy of
  the logbook, which is now read once per upload instead of once per 200 entries.
- Entries imported from an Aurora export stay local by default. Kilter usually
  has them already, and uploading them duplicated the logbook there. They can be
  uploaded on request; entries Kilter has for the same climb, angle and send
  state at most a day apart are skipped. A copy CruxCoach uploaded for one
  imported entry never counts as Kilter's copy of another.
- A quick-log sequence ("Try", "Try", "Top") and any edit of an entry already
  on Kilter now reach Kilter. Kilter takes no updates and refuses a log it
  holds; 0.2.3 sent such an entry again and the upload failed, and the send
  stayed local. The app now deletes Kilter's copy and uploads the entry again,
  also for sends logged this way with an earlier version. An entry Kilter holds
  with other content that was not changed in CruxCoach stays local as a
  conflict and no longer stops the upload of every other entry.
- An entry imported from an Aurora export is no longer uploaded twice when the
  same climb was sent on two consecutive late evenings: it is matched to the
  nearest of Kilter's logs in time, not to the first one of the day.
- A slow Kilter no longer ends the upload with "Cannot reach Kilter". Under
  load Kilter took longer than the 30 seconds the app waited for a 200-entry
  request (field report on the 0.2.4 test build). Uploads now go in requests of
  100 entries and wait up to 90 seconds for an answer; "Kilter is answering too
  slowly right now" is told apart from a missing connection.
- After a timeout, a lost connection or a Kilter error the app tries again by
  itself (after 2, 5, 15, 30, 60 and 120 minutes, once online), and also
  continues a large backlog that one run did not finish. Starting the upload in
  the settings no longer stops when the screen is left.
- A request whose answer was lost no longer turns into "Kilter does not know
  this climb". Kilter writes a request as a whole or not at all and refuses a
  log it already holds; the app notes each request before sending it and
  settles a request without an answer against Kilter's logbook, or, for
  attempts Kilter leaves out of it, by asking Kilter to delete one of its rows
  (Kilter tells whether it held it; the row goes up again). The HTTP client no
  longer resends an upload by itself when the connection breaks mid-request.
- Offline with an expired Kilter session token, the upload no longer asks for a
  new login: it waits for the connection and tries again by itself. An app
  start or a new entry no longer restarts the back-off of these retries, and an
  entry Kilter refused without proof is retried when its pause ends.
- The climb detail no longer clips holds at the board's edge. A climb set on a
  larger board (e.g. 16 x 12) whose holds reach one hole column beyond your board
  was drawn on your board anyway; it is now shown on the size it was set on, as
  the climb list already treated it.
- The map no longer draws a place's sheet under the navigation bar, where
  "Choose this board" sat behind the buttons and a tap hit Back.
- Picking a place from the map's list while a search is typed ends the
  search, so the keyboard and results no longer cover the place.

## [0.2.3] - 2026-09-26

### Changed
- MoonBoard hold sets can be adjusted under “Missing some holds?” in the board
  picker. Changes apply only on confirmation; the empty connection heading is
  removed from MoonBoard settings.
- First-run setup offers optional Bluetooth discovery before board selection,
  shows catalogue downloads explicitly and groups account restoration with imports.
- A skippable visual tour highlights the actual browser and detail controls.
  Users advance through normal actions, including Quicklog and editing in the
  logbook; replay is available from the app menu behind the logo.
- The one-row browser header keeps the logo, board family, angle, Bluetooth and
  filter directly accessible. A compact board picker leaves room for additional
  actions; those that do not fit move into the right-hand overflow menu. Filters prioritise
  grade, status and sorting, with further restrictions under an expandable section
  and vertical choice lists. Resetting filters preserves the board angle.
- Settings show compact titles and controls, with optional explanations behind
  labelled info buttons. Help opens in a scrollable dialog; current status,
  prerequisites and destructive-action warnings remain visible.
- Board & Bluetooth starts with a separate active-board selector, followed by
  options for all boards and then individual boards. Inspecting another board
  does not change the active-board picker context.
- Settings help explains the available choices and their actual triggers in
  English and German, including automatic versus explicit board sending,
  controller connections, timers, imports, backups and data sharing.
- The status filter has a direct "Exclude sent problems" switch synchronized
  with the existing multi-select statuses. Checkmarks and wrapping chips make
  the selection visible on narrow screens.
- MoonBoard hold markers have light and dark outlines for contrast over blue,
  light and dark holds, while preserving the familiar role colours.
- Android 9 (API 28) is now the minimum supported version, as announced in 0.2.2.
- A compact board picker and main menu simplify navigation; header actions move
  into an overflow menu on narrow screens.
- Logbook statistics count distinct problems by their best outcome in the selected
  period: Flash, Sent, then Attempt. Total attempts remain available as training volume.
- Quick logging and playlist generation respect the selected board and browser filters.
- Beta videos open from a compact play button in the climb detail card.
- Supported boards synchronize optional beta media separately from their catalogues.
- Blossom previews are checked against their SHA-256 hash before display and
  local caching, with mirror fallback and a stable placeholder when unavailable.
- Community climbs work on every board, with or without its catalogue: the app
  ships the hold geometry of Kilter, Tension, Grasshopper, Decoy, So iLL and
  Touchstone, so their community climbs are drawn, fitted to your board size and
  lit. The browser says when it shows only community climbs.
- Republishing the holds of one of your own climbs offers to update that climb
  instead of creating a second one.
- The training-list generator plans from one grade range with a rising warm-up,
  names goal and variant apart, lets hard bouldering reach your max and projects
  start there, and never plans below the easiest grade a board has. Lists are
  generated in about two seconds on low-end phones.
- "Start" on a list with a training plan plays the plan with its tries and rests,
  and resumes a list that is already running.
- Nearby sharing lets the receiver choose which of the sender's boards to take.
  A first-time receiver is asked once, on the first setup screen, with the
  sender's boards; the statistics import finishes in minutes instead of hours.
- Logbook imports and restores never wait for a board catalogue download. The
  logbook is in at once; own climbs, an Aurora export and the Kilter backfill of
  your own climbs wait in the background and are linked automatically once the
  catalogue is in, as MoonBoard imports already were.
- Name search waits for a pause in typing instead of running on every letter.
- About lists the open-source licenses, including vendored code and data, and
  links the privacy notice and the source code.
- Replies from the developer are easier to find: the support page shows unread
  badges, reply notifications name their thread ("Developer · Bug report") and
  group under one that opens Bugs & feature requests.

### Fixed
- An entry imported from a Kilter account shows the grade of the angle it was
  climbed at. It took whichever angle the catalogue happened to return first —
  in practice the flattest — so a problem sent at 40° could appear several
  grades too easy, which also skewed the logbook statistics. Where an angle has
  no rating the grade now stays empty instead of borrowing another angle's.
  Existing entries are corrected on the next Kilter or catalogue sync.
- Deleting a logbook entry now sticks. With Kilter sync on it came back at the
  next sync — the duplicate check only knows the entries that are present, so a
  deleted one looked new — and nothing was ever removed on Kilter's side. The
  entry is now deleted there too, and a deletion made offline or while uploads
  are switched off is remembered until it can be carried out.
- Climbs deleted in the Kilter app are no longer fetched back into the board
  data.
- A route logged in Kilter keeps its sequence. Its holds carry the frame they
  belong to, which was read as a single frame, so a multi-frame route collapsed
  into one.
- Entries imported from a Kilter account record their board family and layout
  right away instead of waiting for the next catalogue refresh.
- Logbook entries find their climb whatever spelling the catalogue stores it
  under. The published Kilter catalogue holds three at once — nodash-UPPERCASE,
  nodash-lowercase and dashed-lowercase — and a logbook carries whichever its
  source produced, so name, grade and frames stayed empty for entries whose
  spelling differed from the stored row.
- Opening a climb from the logbook shows it on its own board. The screen
  resolved the climb by any spelling but then asked which board to draw it on
  with the spelling it had navigated with, and that question is answered by an
  exact uuid match — so it missed and fell back to the user's configured board.
- The climb detail screen, the session queue, the Bluetooth name banners and
  the hold renderer resolve a climb the same way. Each carried its own list of
  uuid variants covering a different subset, so the same climb could open on
  the detail screen and show as eight characters in the queue.
- Climbs fetched back from a connected Kilter account show their own board,
  their real holds and their grade. Three things were wrong at once: the
  logbook entry's board field names a product size and was stored as a layout
  (size "12 x 12 with kickboard" became a layout that does not exist, size
  "8 x 12" became Homewall), the hold list names holes and was stored as the
  placement ids everything else uses — which drew a different hold rather than
  failing — and the grade was looked up at the angle the climb was set at
  instead of the angle it was climbed at, leaving a third of the entries
  ungraded.
- Climbs the app fetches back from a Kilter account are stored under the same
  canonical uuid form as everything else. They were kept in the spelling the
  API sent, which made them the only mixed-case rows in the board data: the
  catalogue import did not recognise them and added a second row for the same
  climb, and the logbook kept reading the first one — so downloading the
  catalogue never repaired an affected entry. Existing rows of that shape are
  removed on upgrade and come back correct with the next sync.
- Connecting a Kilter account no longer hides the "Load catalogue" banner.
  Those climbs are the user's own, not a catalogue, but they were counted as
  one — leaving the browser showing a handful of climbs and no way to start the
  download.
- Board catalogue imports preserve the indexes used by existing boards, repair
  missing indexes, and roll back interrupted index preparation. Temporary SQLite
  locks retry the local import with the already verified downloads.
- The browser toolbar retains the familiar Bluetooth, Filter, Logbook, Lists,
  Settings order. Compact-screen priorities independently choose which actions
  remain visible; both the toolbar and overflow menu preserve that visual order.
- Board-sync network warnings update when Wi-Fi or mobile connectivity changes,
  including after reconnecting without leaving the screen.
- Randomized search uses one stable shuffled result set across pages. Duplicate
  problem IDs are removed before display, preventing duplicate-key list crashes.
- Filter counts use the same restrictions as the result list, including hidden
  problems, logged status, hold selection, source and Quantum occupancy filters.
  Fully filtered results are no longer truncated after the first 50 problems.
- MoonBoard legacy problem IDs resolve consistently for videos and logged status.
- Playlist generation publishes the board selection before profile loading and
  reuses candidate pools for planned grade bands.
- The floating action button no longer covers the last playlist card's actions.
- Unverified local shares preserve existing board geometry and LED mappings while
  keeping historical first-import formats and resumable transfers supported.
- Relay events are authenticated before subscription-local duplicate suppression;
  oversized and excessively nested messages are rejected before JSON parsing.
- Video provider labels follow the actual destination, and addressed community
  links retain their author when resolving a climb.
- Local transfers and legacy APK extraction have resource limits. Session commands
  have a generous burst allowance and a sustained rate limit for joined peers.
- App updates verify the archive package and version name as well as its hash and
  signing history.
- Board map search no longer freezes the app: results are computed from a
  prepared index in the background instead of on every keystroke.
- Starting and then cancelling account restoration during setup no longer turns
  on the encrypted data backup; only a successful restore does.
- Importing a backup from another account now moves its local drafts to the
  active account instead of leaving them invisible. Published problems keep
  their original author.
- Custom statistics date ranges no longer include the day after the end date.
- Training plan steps show the grade for their pinned angle.
- Import and export results stay visible long enough to read, the board picker
  shows a loading state instead of "no preview", pasted public account IDs and
  unrecognised keys are explained, tour hints stay legible over busy screens,
  long list names no longer fill the top bar, and singular counts read
  correctly.
- The venue sheet on the board map scrolls, so venues with several boards show
  every board; map search shows a searching state instead of a premature "no
  results"; the expanded nearby banner has a visible collapse control.
- The board picker offers the optional Bluetooth family search in the browser
  too and states what was recognised and that model and size still need to be
  chosen.
- The board picker in the browser top bar only takes the width its name
  needs (still capped), so short board names leave room for logbook, lists
  and settings as direct icons.
- Closing the climb search with its "clear search" button really clears the
  query instead of leaving an invisible filter on the list.
- Switching Bluetooth off while a board is connected now ends the connection
  in the app too, instead of still showing the board as connected.
- Shorter top bar titles (Logbook, Editor, Account key) so they no longer wrap
  next to the action icons.
- Sharing the board with other apps (CruxRelay) no longer interrupts with a dialog
  after every connection. The connection sheet explains it on an info card, the first
  tap on "share" is the one-time consent, and a switch there chooses whether sharing
  starts automatically with every board connection.
- The custom statistics date range keeps its OK and Cancel buttons reachable when
  the keyboard opens in text entry mode.
- Cancelling "delete entry?" returns to the entry you were editing instead of
  closing both dialogs.
- LED colour swatches announce their colour name and selection to screen readers.
- In the expanded nearby banner, tapping the climb opens it on every screen and only
  the arrow collapses the banner; the card no longer swallowed those taps.
- The nearby banner drops the board signal strength; the connection sheet still shows
  it where it helps to pick a board.
- The tour points at where the logbook actually is: the direct icon when it fits in the
  top bar, otherwise the overflow button, without hedging about narrow screens.
- Shorter, more focused tour and sharing explanations.
- Import and export results count properly: "1 climb note", not "1 climb notes"
  or "3 category(ies)".
- The tour marks the menu entry to tap and no longer shows two skip buttons at once.
- Session summaries include attempts, not only sends.
- Deleting logbook data starts with no board selected and uses full-height rows.
- Import errors no longer quote the selected file, explain exports from newer
  versions, and MoonBoard CSV errors are localised. The catalogue page formats
  the last sync time, and the training list generator no longer claims an empty
  logbook when a board merely has too few sends.
- CruxRelay guests notice a vanished board or relay operator within seconds and
  disconnect instead of staying attached to a dead link.
- Logs of CruxCoach community climbs stay out of the Kilter upload, where Kilter
  cannot match them and they could block the logs behind them.
- A publish confirmation starts one publish, however often it is tapped, and the
  duplicate check no longer fails when several climbs share the same holds.
- Topping a climb continues an open attempt from earlier in the session or day
  instead of logging a second entry; commented attempts stay their own entries,
  and the player counts attempts toward the following send.
- "Random" picks varied climbs instead of nearly always the same one.
- Lists: a taken name says why it cannot be created, "new list" with an existing
  name adds the climb instead of removing it, Favorites and Ignored are
  translated, a list of unavailable climbs no longer claims to be empty, and
  "Add to list" keeps the new-list field reachable and closes the keyboard.
- Each crash report is listed once, with the developer's replies in its thread.
- An Aurora export imported before the Kilter catalogue no longer loses the entries
  it could not match yet, and the file import no longer stays disabled forever
  when no board catalogue is chosen.
- Back closes the open main menu instead of leaving the app. Notifications are
  requested once per install and Bluetooth once after granting nearby devices.
- Leaving the first setup step keeps the suggested board, and the board label is
  right after a cold start.
- A session left over from a closed app is ended instead of revived.
- Clearing the editor keeps the board and angle and can be undone.
- Deleting board data starts with nothing selected, and a deleted board size
  disappears from the picker.
- Offline, a catalogue download no longer blames battery optimisation, a failed
  update check says so, and the map shows its offline hint only before it ever
  loaded.
- The "still on the board" banner covers only climbs the board received and does
  not survive restarts.
- Donation and Lightning dialogs, feature requests and crash reports are named
  consistently in English and German, and import previews use plural forms.
- The notification-settings shortcut opens the app page while the whole app is
  blocked.
- The hold search shows its heading once, the setter list names its board, and
  statistics labels no longer break mid-word.

## [0.2.2] - 2026-08-29

Training playlists you can actually play — climb by climb, with rests,
one-tap logging and a summary at the end — either from a list of your own
or generated from your logbook. Bring that logbook across directly from the
installed Moon app or its CSV export. Quantum Boards join CruxCoach with
authoritative live layers and overlap-aware browsing, while CruxRelay keeps
compatible board apps on one connected wall. Two more MoonBoards, clearer
board selection and sending, per-board data deletion, and app updates that
no longer depend on one download server round out the release.

### Added
- **Import your MoonBoard logbook** — bring the ascents and attempts you
  already logged in the official MoonBoard app across, either from its CSV
  export or, if you have no export, through a one-shot on-device transfer
  you switch on yourself and switch off again afterwards. Entries land on
  the right MoonBoard problem, at the right angle, on the day you climbed
  them, and re-running a day updates it instead of duplicating it.
- **Quantum Board support** — connect to Quantum controllers, browse their
  catalogues and keep the layer rack synchronized with the controller's
  authoritative readback, including climbs sent by other apps. The browser
  can restrict results to no occupied-layer overlaps or allow at most one.
- **Training playlists** — a playlist is a session you can play. One climb
  at a time on a full-screen player, sent to the wall as it comes up, a
  rest countdown that already shows what's next, *Sent it* / *Attempt*
  logging without leaving the screen, and a closing summary with total,
  active and rest time. You can add a climb to a running session from
  anywhere in the app, connect to your board straight from the plan
  screen, and share a playlist by link the way you share a climb.
- **Let CruxCoach build the session** — choose a training type (pyramid,
  power endurance, volume, max strength, or working your open projects), a
  duration, an angle, and where you are in your session (not warmed up,
  warmed up, end of training). The generator picks the climbs and the
  rests. Grades come from your own logbook — the grade you repeat reliably
  and the one you flash — not from a fixed table, and at the end of a
  session it deliberately backs off from max-effort climbing. It shows you
  what it based the plan on, and says so when your logbook is still too
  thin to judge.
- **Or say what you want yourself** — a manual session takes a grade range,
  how many climbs, how many tries each and the two rest lengths, and builds
  exactly that. The range is a limit, not a suggestion: nothing harder or
  easier is substituted in, and if your board hasn't got enough in range
  the session comes up short and says by how many.
- **The session shapes are adjustable** — a pyramid runs from three to six
  tiers, and an interval set is any number of sets of any number of climbs,
  rather than 4x4 being the only shape on offer.
- **Play any list you've saved** — Favourites and your own lists included:
  in list order or shuffled, with a rest between climbs, continuing either
  manually, after a send, or after every logged attempt. A list can also
  keep a training plan of its own — the same climbs, but with your order,
  your repeats and your rest times — without changing the list itself.
- **Two more MoonBoards** — the original **MoonBoard 2010** and the **Mini
  MoonBoard 2025** join the five variants already supported, each on its
  own measured board photo, with its hold sets drawn on it. Browse, send
  and create on them the same way as on the others.
- **MoonBoard: how a problem is meant to be climbed** — problems now carry
  *Footless*, *Footless + kickboard* or *No kickboard* where the setter
  said so, and any other instruction the setter wrote appears as its own
  line.
- **MoonBoard: your climb stays on the wall** — a MoonBoard controller
  clears its LEDs the moment the last app lets go of it, which is why a
  problem you were still working kept going dark. CruxCoach now holds the
  connection open for as long as the climb is meant to be lit, and tells
  you when the board is ready for you to send it again.
- **MoonBoard LED position** — choose on every MoonBoard whether the existing
  LEDs below the holds, above them, or both should light. Finish holds and
  positions without an upper LED safely stay lit below. Existing installs keep
  the previous below-only behaviour.
- **CruxRelay — compatible board apps can use the connected wall** — most
  board controllers only talk to one app at a time, so CruxCoach stands in
  for the board and forwards their climbs. Sharing follows the host's direct
  board connection and stays available even with no guest connected; a host
  disconnect or explicit stop ends it. CruxCoach names a relayed climb when
  it can resolve it, shows a notification throughout, and restores the
  phone's Bluetooth name when sharing ends.
- **Tap your last board to reconnect** — the board you used last is
  remembered and offered as a card in the connect sheet. Tapping it
  connects straight away instead of scanning the room again.
- **Decide when a climb goes to the wall** — *Immediately* when you open a
  climb, or *Tap to send*. CruxCoach now finds out on connecting whether
  your controller takes one app or several, tells you which it found, and
  keeps a separate setting for each case — so a board you share with
  others doesn't have to behave like the one at home.
- **Auto-disconnect can be switched off** — the board connection stays
  open until you disconnect it yourself.
- **Keep a session to yourself** — when you start one you choose whether
  nearby CruxCoach users can see and join it, or whether it stays on your
  phone.
- **Delete the data of one board instead of all of them** — both *delete
  board data* and *delete logbook data* now let you pick which boards they
  apply to. Your own climbs and community climbs are always kept.
- **Update sources are now a list, not a pair** — CruxCoach asks every
  known source for the newest version and takes whichever has it, so a
  single unreachable — or simply out-of-date — server can no longer hold
  updates back. Zapstore is one of those sources. The APK itself may come
  from any of them; it is installed only after its checksum and signature
  match, exactly as before. The list is fetched at runtime, which means a
  download server can be added or retired without anyone having to install
  a new version first.
- **Choose what happens when an update is found** — just notify (unchanged
  default), or let CruxCoach download and verify it automatically before
  asking Android to install it. Android always leaves the final confirmation
  or rejection to you; CruxCoach does not install updates silently.
- **Android 8.0 and 8.1: this is the last version** — 0.2.3 will require
  Android 9. CruxCoach now says so on affected devices instead of letting
  them wait for updates that can never arrive. Nothing breaks: the app
  keeps working and your data stays where it is — there just will not be
  further updates. This notice is why the change is announced here, one
  release before it takes effect.
- **A count of verified updates — and a switch to turn it off** — once an
  update has been downloaded and verified, CruxCoach may report that one
  fact: which version, and which source it came from. Nothing identifies
  you, your device or your installation, it happens at most once per
  version, and it never affects whether you get an update. It is on by
  default and can be switched off under Settings → Updates. Builds other
  than the official ones have no counter at all.
- **CruxCoach speaks up when board updates stop arriving** — a background
  catalogue sync that quietly fails looked exactly like a successful one.
  After three missed cycles the sync card now says so, with a tap to sync
  right away.
- **Spreadsheet-friendly data exchange** — save or share the user-facing
  logbook, bundled private climb notes, lists/playlists and own climbs as JSON,
  a CSV ZIP or an Excel workbook. CSV and Excel add readable Font and V grades
  alongside the underlying values. JSON and CSV are round-trip formats; Excel
  is deliberately export-only and says so in the UI.

### Changed
- **Playlists are called playlists** — Kilter and Aurora call them that in
  their own apps, while CruxCoach still said "circuits" during import.
  Every visible label now says playlist.
- **A calmer climb browser** — the bar above the list echoing your active
  board, layout, size and angle is gone. It repeated what settings already
  shows and cost a row of screen on every scroll. The header now carries
  the CruxCoach mark instead of a title that wrapped onto two lines.
- **The draft badge agrees with itself** — a climb you have published
  counts as published in the browser *and* in its detail screen; the two
  could disagree before.
- **The first browse of a newly added board is quick** — importing a single
  board on its own used to leave that board's first browse noticeably slow.
- **Releases carry a v3 signature** — this is groundwork rather than a
  feature: it is what allows the signing key to be replaced later without
  every installed copy refusing the update. Nothing changes for you now;
  the key is unchanged and updates behave exactly as before.

### Fixed
- **Manual exchange no longer over-promises hidden data** — JSON and CSV
  round-trip the user-facing logbook, bundled private climb notes,
  lists/playlists and own climbs, and older CruxCoach JSON backups remain
  importable. The separate encrypted cloud backup continues to use the full
  recovery codec, including internal profile and training data.
- **Playlist selection now has one source of truth** — choosing a climb from
  the playlist's list view updates the existing player instead of opening a
  second, non-functional playlist screen. Detail-screen light actions continue
  to work while playback is active, automatic mode sends the selected climb,
  and Nearby advertises that same current climb.
- **Quantum overlap filters now affect the browser rows as well as the count** —
  controller-reported layers are hydrated to their climb geometry before the
  zero-overlap and at-most-one-overlap predicates are applied.
- **Quantum controllers that do not answer the optional live-state read stay
  usable** — CruxCoach now falls back to the controller's explicit route-list
  command on the same connection instead of dropping an otherwise healthy
  link before a climb can be sent or live layers can be resolved.
- **No "matching allowed" badge where nobody was ever asked** — that is a
  Kilter setting. On MoonBoard problems and on community climbs CruxCoach
  was showing an answer to a question the setter never got, so the badge
  now appears only where the answer is real.
- **Some boards failed on the very first download** — a fresh install pulls
  seven catalogues one after another, and each got a single attempt at
  finding its files. One unlucky moment lost a whole board while its
  siblings came through. Each catalogue now retries before giving up.
- **Board catalogues no longer settle on an outdated copy** — the list of
  files to download is published to several relays, and one that was
  offline during the last update still holds an older version. Choosing
  between the answers went by the wrong timestamp, and where two of them
  matched, by whichever relay replied first. Two phones could end up on
  different catalogues, and one phone could change its mind between syncs.
  The newest list now wins, and every device agrees on which one that is.
- **Hold and zone filters reset when you switch boards** — a filter drawn on
  one board stayed active on the next, where those holds mean nothing: an
  empty list under a filter banner that looked correct.
- **Nobody is told to climb during a shared rest** — in a session you had
  joined, your phone showed the next climb ready to go while the host was
  still counting down a rest and the wall was showing something else.
  Rests now reach everyone in the session, including anyone who joins
  while one is already running, and pressing *next* on a joined phone
  skips the rest rather than skipping a climb nobody had tried.
- **"Immediately" is honoured in a shared session too** — hosting a shared
  board forced the manual send button even when you had chosen to send
  immediately.
- **Turning Bluetooth on from the connect sheet no longer closes the app** —
  tapping the Bluetooth icon with Bluetooth off, before CruxCoach had ever
  asked for permission, crashed it outright.
- **No more downloading an update that cannot be installed** — after an
  update was interrupted, CruxCoach could keep fetching and verifying an
  older version on every check, only for Android to refuse it at the last
  step. That is a 34 MB download for a guaranteed failure, repeated
  forever and paid for on mobile data. It now notices that the version it
  is holding is not newer than the one you are running, and drops it.
- **Sharing CruxCoach handed out an old app** — the QR code under *share
  CruxCoach* was built from the sharing phone's own version, so a phone on
  an older build pointed everyone it met at that older build, and the link
  broke whenever the download host changed. The QR now opens a download
  page that always resolves to the current release, and falls back to
  another host if the first does not answer.
- **A re-download you asked for is never dropped in silence** — if Android
  is holding the sync back or CruxCoach is missing network permission, it
  now tells you which, instead of appearing to do nothing.
- **Swiping between climbs no longer rolls back the send button** — a climb
  page prepared in the background could come back with the send settings it
  had at the time, hiding the send button until you touched the setting
  again.
- **The angle picker opens instantly** — opening a climb walked the entire
  catalogue just to find out which angles that board offers.
- **A generated session no longer ignores an imported logbook** — grades
  from a logbook that came in from Kilter were not reaching the generator,
  so it planned as though you had no history at all.
- **A session that comes up short says so** — when the board has too little
  in the grade range you asked for, the generator now tells you how many
  slots it could not fill instead of handing you a shorter session with no
  explanation.
- **Footless survives being shared** — a MoonBoard problem sent to you by
  another climber arrived without the setter's *footless* instruction.
- **No ascent logging for a climb that is not in your catalogue** — the
  logging buttons were offered where there was nothing to log against.
- **The session summary counts flashes and grades like the rest of the
  app** — a first-try repeat of an old project was counted as a flash there
  but nowhere else, and Font grades could land in the neighbouring bucket.
- **The what's-new dialog can be scrolled** — on a small screen, or with a
  large system font, everything below the fold was simply unreachable,
  and the dialog cannot be dismissed by tapping outside it.
- **Deleted community climbs stay deleted** — a phone that only picks up the
  daily catalogue, never the live take-down, now also remembers that a climb
  was delisted, so a stray relay can't put it back in your browser.

## [0.2.1] - 2026-07-11

Zone search on the board photo, Kilter circuits arriving as lists,
share links for every climb and lists that span all your boards — plus
an offline share that now actually delivers the board database and a
more reliable connect, import and updater underneath.

### Added
- **Zone search** — in the hold search, drag a frame on the board photo
  and only climbs that live entirely inside that area match; combines
  with the hold filter.
- **Kilter circuits import as lists** — logging in with your Kilter
  account now also pulls your circuits and turns each one into a local
  list, alongside ascents and bids. Runs with every logbook sync and
  shows up in the import summary as a list count.
- **Share any climb** — community climbs keep their existing link form;
  catalogue climbs (and community climbs that arrived via the daily
  catalogue) are now shareable too. Every link opens directly in
  CruxCoach.
- **MoonBoard 2016 and 2024 are adjustable** — both variants now offer
  25° and 40° in browse, detail and the creator, matching the official
  catalogue. (Their 25° problems appear once the published board
  snapshot next refreshes.)
- **Weekly consistency instead of day-streaks** — rest days are part of
  training, so day-streaks read 1–3 forever. The records row now shows
  average sessions per week (last 8 weeks) and a week streak —
  consecutive calendar weeks with at least one session; a rest day never
  breaks it, a full week off does.
- **Board download over mobile data (opt-in)** — the initial board
  database download can run over mobile data after an explicit
  confirmation with a data-size warning; an explicit per-board reload no
  longer waits for WiFi either.
- **"Newest" sort** in the climb browser — order the catalogue by when a
  climb was created; combined with the ascending/descending toggle this
  covers both newest-first and oldest-first.

### Fixed
- **Offline share: the board-database import works now.** Receiving the
  board database from a friend's phone aborted with an error right at
  the end of the import. The receiver now understands the shared
  database format: every board's climbs stay on their board, the
  sender's private drafts stay private, and gym locations come along.
  The sender also serves a consistent snapshot of its database, so a
  sync running in parallel can no longer corrupt the transfer. And the
  transfer no longer times out while the sender is still preparing that
  snapshot: preparation is much faster now, and the receiver politely
  waits for it instead of giving up after 30 seconds.
- **Kilter login errors are visible now** — a wrong password or a failed
  logbook import used to fail silently; every login and import failure
  now surfaces in onboarding and in Settings.
- **Kilter logbook import hardened** — re-syncs no longer overwrite the
  quality rating or comment you edited locally, a very large logbook no
  longer crashes the import, transient network errors are retried
  automatically, big uploads keep partial progress on a mid-way failure,
  and error messages are localized and readable. A failed onboarding
  import is no longer a dead end: your credentials are kept and a retry
  returns to the preview.
- **Sessions-per-week counted right** — the "Sessions/Woche (8 W.)" tile
  divided by the time since your first session instead of the full
  8-week window, inflating the figure for young logbooks.
- **Climb links open while a climb is already on screen** — tapping a
  shared climb link was silently ignored when the app was already
  showing another climb's detail; it now opens the linked climb, and
  Back returns to the browser.
- **More resilient backup and message delivery** — encrypted cloud
  backups now target only servers verified to accept them (a provider
  that rejects backup uploads was dropped from the defaults; it made
  every backup report a partial failure), and relay discovery gets a
  third bootstrap relay. Sending a message to the developer (feedback,
  crash report, donation note) now completes in the background even if
  you leave the screen right away.
- **Calmer, more reliable board connect** — connection retries happen
  quietly in the background (noticeable especially on Android 10) and
  the legacy "experimental" connect toggle is gone.
- **In-app updater reliability** — an update notification you swiped
  away comes back; dismissing a version stops muting newer ones; a
  download interrupted by a process kill resumes instead of stranding;
  and update checks are no longer throttled for hours right after a
  reboot. The whole pipeline is also hardened: a transient system error
  during a download can no longer crash the app, the post-install
  cleanup can't be lost anymore (no more stale "install" notification
  after a successful update), the install-consent dialog is delivered
  reliably on newer Android versions via a tappable notification, and
  release APKs carry the signature scheme some ROMs need to verify the
  update (with a graceful hand-off to the release page where
  verification still isn't possible).
- **Board sync survives a failed chunk** — a single failed chunk
  download no longer aborts the whole board-database refresh.
- **What's-new popup could be dismissed by accident.** On the first
  launch after an update, the highlights dialog could be closed by
  tapping outside it or pressing Back, which silently marked it as seen
  — so some users never actually read it. It now closes only via its
  buttons. Because of this, the 0.2.1 highlights dialog carries a short
  recap of the 0.2.0 board additions for anyone who missed them.
- **Announcements stayed collapsed once read.** Tapping an announcement
  marked it read but also truncated it with no way to expand again; read
  announcements now stay fully readable.
- **Logbook labels lead with the outcome** — sends now read "Sent · 3
  tries" ("Top · 3 Versuche"), open projects "Open · 3 attempts"
  ("Offen · 3 Versuche"), so the two can't be confused; true flashes
  stay "Flash".
- **Grade-true stats, honest flashes** — the grade pyramid (and related
  charts) grouped Font grades through the V-scale, so a 7b top could
  display as 7b+; buckets now follow the displayed grade directly. And a
  first-try send only counts as a flash if it was the first logbook
  contact with that climb at that angle — attempts in earlier sessions
  disqualify it.
- **Backup restore is now lossless.** Restoring a backup (file import or
  Nostr cloud backup — same format) used to fold the built-in "Ignored"
  list into Favorites (hidden climbs resurfaced in browse — and came back
  favorited), strip Aurora circuits of their color/description and their
  re-import idempotency key, drop the Kilter authorship that keeps an own
  published climb re-publishable, reset benchmark markers, detach
  boulders from the workout they were logged in, and silently skip
  legitimately-distinct same-day log entries as "duplicates". All of
  these now round-trip exactly.
- **Offline share: private drafts never leave the device.** The served
  board database is a checkpointed snapshot with the sender's unpublished
  drafts (and the Kilter publish log) removed *before* transfer —
  previously they travelled along and were only filtered out during the
  receiver's import. The snapshot is also WAL-safe now (no more missing
  newest climbs in rare timing windows), and sharing between different
  app versions aborts cleanly up front instead of half-importing.

### Changed
- **Saved lists show all your climbs, across every board** (FEAT-023) — a list
  (Favoriten + custom lists) is your own selection, so it's no longer filtered
  down to your currently-configured board. Every entry appears with its board
  badge (Kilter Original vs Homewall now distinguished). Sending a climb that
  doesn't fit your active board is refused with a clear message — including the
  case where none of its holds map to your board — so nothing lights up
  incorrectly. When a list spans several boards, a **multi-select** filter row
  lets you narrow it — pick one or several boards at once, a whole brand
  ("alle MoonBoard"), or a specific variant (MoonBoard Masters 2019, Kilter
  Homewall). Entries whose board catalogue isn't downloaded are flagged
  ("N not shown"), not silently hidden.
- **Portrait only** — the app is locked to portrait orientation.

## [0.2.0] - 2026-06-21

> 0.2.0 is the multi-board release. CruxCoach now speaks **MoonBoard** as
> well as Kilter: browse the MoonBoard problem catalogue with the same
> filters you already know, light up problems on your physical board over
> Bluetooth, and pick your MoonBoard in onboarding or Settings next to the
> Kilter variants. The board-locations map and the find-your-gym picker
> that grew on the 0.1.5 line ship here too — now spanning both board
> families, with the map showing MoonBoard gyms worldwide. The default LED
> colours also got a refresh, with a one-time migration that leaves your
> custom colours alone.
>
> (0.1.5 was never released on its own — its work is folded into 0.2.0.)

### Added
- **MoonBoard support** (FEAT-027) — CruxCoach's first non-Aurora board.
  Browse the MoonBoard problem catalogue with the same browser surface as
  Kilter (grade / angle / setter / ascensionist filters all apply), open a
  problem detail screen, and send it to your physical MoonBoard over
  Bluetooth (Nordic UART). Five variants ship: **MoonBoard 2016 (40°)**,
  **Masters 2017** and **Masters 2019** (25° + 40°), **Mini 2020**, and
  **MoonBoard 2024 (40°)**. The 2024 set landed after our problem-catalogue
  dump, so for now it carries only the BoardSesh-community problems; the
  other four ship the full MoonBoard catalogue.
  Pick a MoonBoard in onboarding or Settings; the always-on
  *"passt auf mein Board"* fit filter is brand-aware.
- **Real board imagery for MoonBoard** (FEAT-029) — each variant renders
  on CruxCoach's own measured board photo with a per-hold coordinate map
  instead of a generic grid; a procedural grid (11 columns × the variant's
  row count — 18, or 12 for Mini 2020) remains the fallback.
- **Unified board picker** — every picker site (onboarding + Settings +
  the map's "browse this board") now offers the same three categories:
  Kilter Original / Kilter Homewall / MoonBoard.
- **MoonBoard gyms on the map** — the board-locations map and the
  find-your-gym picker now span both families. A **brand filter**
  (Kilter / MoonBoard / all) joins the existing filters, MoonBoard gyms
  render in a distinct colour, and searching a MoonBoard gym resolves it
  to the right variant. Offline model unchanged — locations still arrive
  in the synced data, no live fetch.
- **Map venue grouping + clustering** — boards at the same place (a gym
  with both a Kilter and a MoonBoard, or Original + Homewall) collapse to
  one pin whose detail sheet lists each board; dense regions cluster into
  count bubbles that expand on tap. Keeps the map legible now that two
  catalogues' worth of installations are plotted.
- **Tension, Grasshopper, Decoy, So iLL and Touchstone** (FEAT-031) — five
  more Aurora-protocol boards join Kilter and MoonBoard as fully interactive:
  browse each board's catalogue with the same filters, open a problem, render
  it on the board, read the hold heatmap, light it up over Bluetooth, and set
  your own climbs (published to the CruxCoach community). Pick one in Settings →
  board model. Their catalogues sync from Blossom like Kilter's; Tension also
  pulls a daily delta. Authored climbs stay on their own board — a Tension climb
  never shows up on Kilter, and Kilter keeps receiving Kilter climbs published
  by any version.
- **Variable climb angle** (FEAT-033) — climbs that exist at more than one
  angle now expose a board-specific angle control in both the climb browser
  filter and the Climb Creator, so you pick the angle your board is actually
  set to. The setter's original angle is shown as info. MoonBoard keeps its
  fixed per-variant configs.
- **Logbook "Verlauf" / sent-climbs history** (FEAT-032) — a history of the
  climbs you've sent, recorded automatically on a board-send (deduplicated,
  in your configured grade scale). Each entry carries a board badge and a
  board comparison, you can multi-select entries to delete, and the screen
  is fully localised.
- **Per-board stats heatmap selector** (FEAT-039) — the statistics sheet now
  has a board dropdown, gated to the boards you've actually logged on, so the
  hold heatmap can be read per board instead of mixing catalogues.
- **Combinable status filter in the browser** — the single status chip is now
  a multi-select set: **Neu** / **Versucht** / **Geschafft** combine as an
  OR-union (empty = Alle), unlocking views like "Versucht only" (open
  projects) or "touched, not new". Plus an **"ungraded only (projects)"**
  browse mode (ungraded climbs hidden by default) and an **"ignore unwanted
  climbs"** action so dismissed climbs stop being suggested.
- **Mounted-hold-set (hsm) filter** in the browser — narrow the list to
  climbs that use only the hold sets actually mounted on your configured
  board.
- **Browser quality-of-life** — a reset-filters button and scroll-position
  preservation when returning from a climb detail; a filter-terms info dialog
  and a **Moves** sort option; and a tap-to-zoom board preview in the board /
  gym picker.
- **Climb-list detail board badges** — each climb in a list now shows a
  board-brand badge, and the list detail reconciles its count as
  *"X of Y on this board"* against the global list count.
- **Foreign-brand map layer + egym Wellpass** — Aurora and 12climb
  installations appear as a toggleable "Other boards" info layer on the map
  (locations only — no catalogue or Bluetooth send for these two). A new
  **egym Wellpass** filter + venue badge flags gyms that accept it. Curated
  overrides correct a handful of mis-classified venues.
- **Board Locations Map** (FEAT-015) — interactive world map of all
  known Kilter Board installations, rendered locally with MapLibre +
  OpenFreeMap (no Google Maps, no API key, no proprietary tiles).
  Filters for layout family (Original / Homewall), Public-only,
  *Matches my board*, country, access type, adjustability, and size.
  Tap a marker for a detail sheet with address, phone, email, website,
  Instagram, and a "Browse climbs for this board" deep-link into the
  catalog filtered to that exact layout + size. Stats tab aggregates
  the visible markers by country, access type, adjustability, and
  size. Public-only by default; Homewall installations off until the
  user opts in.
- **Find-your-gym picker** (FEAT-007 Phase 1) — *Settings → Board-Größe
  → Ändern → Halle suchen* searches the locations dataset by gym name
  and lists the physical walls at the matching gym, ordered by how
  common that wall configuration is across all gyms. Picking a wall
  applies the right layout + product-size in one tap, no hardware
  knowledge required. The dialog still has a manual size list as the
  fallback path.
- **Always-on Board-Fit filter** in the climb browser — climbs that
  cannot exist on the user's configured board (wrong edge geometry)
  are filtered out of every list view. The filter is intentionally
  not user-togglable.
- **Map data attribution** — `NOTICE`, `THIRD_PARTY_LICENSES.md`, and
  `LEGAL.md` now cover MapLibre Native, mapbox-android-gestures,
  OpenFreeMap, OpenMapTiles, OpenStreetMap (ODbL), and the
  `@hangtime/climbing-boards` dataset.

### Changed
- **Community-climb authoring extended to every interactive board**
  (FEAT-031) — the Climb Creator no longer only authors Kilter climbs. The
  Aurora-family boards (Tension, Grasshopper, Decoy, So iLL, Touchstone) and
  MoonBoard can now author climbs published to the CruxCoach community,
  board-scoped so a climb stays on its own board. Kilter additionally gains
  publishing of your **own authored** Kilter climbs (surfaced in detail, the
  my-climbs list, and the logbook), and a backfill of your own authored and
  logged climbs from the Kilter API so PowerSync-only climbs (the ones the
  REST catalogue doesn't return) still render.
- **Logbook entries show more provenance** — a mirror-indicator badge on
  logbook entries (now a visible, non-clipping badge), and the log comment is
  shown both in logbook entries and in the climb-detail history.
- **Default LED colours refreshed** — the CruxCoach preset is now
  start = magenta, hand = blue, finish = green, foot = red (previously
  orange / blue / magenta / mint). A one-time migration on first launch
  moves anyone still sitting on a *previous* default preset onto the new
  one; genuinely custom colours and the official Kilter preset are left
  untouched.
- **Board database re-partitioned for two catalogues** — folding in the
  MoonBoard catalogue roughly doubled the board DB. Browse/count queries
  are now partitioned by board layout (layout_id denormalised onto
  `climb_stats` with rebuilt covering indexes), so a query for one board
  no longer scans past the others and detail/browser load stays fast.
- **BLE transport rework** + board-browser sort options, plus a slimmer
  APK (arm64-only native libs).
- **Connection-sheet permission flow** — opening the BLE connection
  sheet now re-checks the runtime permissions instead of relying on
  the cached pre-onboarding answer, so users who revoked permission
  in OS settings get prompted again at the right moment.
- **Singleton-init failure logging** — the eleven `runCatching {
  ... }.onFailure { ... }` sites in `CruxCoachApp.onCreate` now log
  via `Log.w` with attached stack traces instead of `Log.d` (which
  R8 strips from release builds). Triaging "X failed silently on
  startup" reports is no longer a guessing game.

### Fixed
- **MoonBoard send used the wrong variant** when the climb's board differed
  from the configured one (e.g. opening a Mini 2020 climb from a list while
  set to MoonBoard 2016) — the BLE encoder now takes the variant from the
  climb being sent, not the active-board preference, so the lit holds match.
- **MoonBoard browser was empty** on first open — the Blossom manifest
  parser required a `productId` the MoonBoard catalogue chunk doesn't
  carry; it is now optional, so MoonBoard climbs import and list.
- **Slow MoonBoard detail / browser open** — a shared per-angle index was
  scanned across all catalogues; the layout-partitioned indexes (above)
  bring opening a MoonBoard problem back to near-instant.
- **BLE menu stayed open after a MoonBoard auto-connect** — the
  connection sheet now closes on auto-connect for MoonBoard the same way
  it does for Kilter.
- **Sync banner briefly read "done" mid-sync** — during the MoonBoard
  phase the two-catalogue sync banner no longer leaks the Kilter phase's
  completed state; it shows the active phase through to finalising.
- **Map screen no longer dead-ends silently.** `MapViewModel.init`
  now catches DB / flow throws (e.g. the brief schema-migration
  window on a 0.1.4 → 0.2.0 upgrade), exits the loading state, and
  surfaces a snackbar instead of staring at an infinite spinner.
- **Tile-server outage now visible.** A 4 s reachability probe runs
  once when the map opens; if OpenFreeMap is unreachable the user
  gets a *"Kartenanbieter nicht erreichbar"* snackbar instead of a
  grey canvas with markers and no explanation.
- **Marker actions no longer crash.** Phone / email / web / "open
  in Maps" intents on `BoardLocationDetailSheet` are wrapped in a
  safe-launch helper that catches `ActivityNotFoundException` and
  shows a toast, so devices without a dialer / mail / browser don't
  bring the app down.
- **Backfill cannot wipe locations on an empty source chunk.**
  `BoardDatabaseImporter` now refuses to `DELETE FROM` the local
  `kilter_board_location` / `kilter_board_wall` tables when the
  attached source chunk has zero rows; a pipeline glitch can no
  longer silently empty the map after a sync.
- **Backfill cache files no longer race the full sync.** The
  one-time locations backfill writes its chunk cache to
  `blossom_backfill_…sqlite3` instead of the same path the regular
  full-sync uses, closing the cross-coroutine cache collision
  window during the 0.1.4 → 0.2.0 upgrade.
- **Backfill cannot hang forever.** A 120 s wall-clock cap on
  `backfillLocationsIfMissing` retires stalled chunk downloads
  (captive portal, dead TCP socket) that previously pinned the
  in-app *"Standorte werden geladen"* indicator until the next
  process restart.
- **Picker no longer disables silently on transient DB failure.**
  `GymBoardPickerViewModel` wraps its three coroutine launches in
  `try/catch`, so a brief read error in `countWalls()` /
  `productSizeFrequency()` / `searchLocations()` no longer leaves
  the picker permanently dark with no log trail.
- **Audit trail for `replace-all` imports.** `importLocations` /
  `kilter_board_wall` imports now log a release-visible
  *before → after row count* line, so support requests about
  "my map is empty / suddenly different" have something to grep.

### Security
- **Marker-action input sanitisation** (FEAT-015 hardening) — the
  phone / email / website rows in `BoardLocationDetailSheet` now
  validate their inputs before launching an intent. Phone strings
  are stripped to a dialer-safe character class (`[0-9+\-() ]`) and
  rejected entirely if no digits remain; mailto launches go through
  `EXTRA_EMAIL` against `ACTION_SENDTO` with a `Patterns.EMAIL_ADDRESS`
  check, closing the previous header-injection arm (`?subject=…&bcc=…`)
  where a malicious upstream entry could pre-compose the user's
  mail client; website launches parse the URI and accept only the
  http / https schemes (`httpx://`, `javascript:`, `intent://`,
  `file://` are now rejected, where the previous `startsWith("http")`
  guard would let `httpx://attacker.example` through).

### Internal
- **Test coverage backfill** — new unit tests for `MapFilters.apply`,
  `MapStats.from`, `GymBoardPickerViewModel`; a JDBC-driver
  integration test suite for `BoardLocationRepositoryImpl`;
  `MigrationSmokeTest` extended to cover the FEAT-015 tables;
  `FakeBoardLocationRepository` test fake added.
- **MoonBoard + multi-brand test coverage** — `BoardBrand` /
  `MoonBoardVariant` domain tests, the MoonBoard BLE frame encoder,
  brand-aware `MapFilters` and gym-picker variant resolution, the
  `board_brand` location schema/repository round-trip, and the
  one-time LED default-colour migration (every branch).

### Internal / Build
- **Core-library desugaring + lint gate** — the build now enables core
  library desugaring, backporting newer `java.*` APIs into the APK so they
  resolve on older Android, with a lint gate to catch old-API regressions.
- **Old-API crash fixes for Android < 12** — the expedited board-sync /
  update workers now override `getForegroundInfo`, so they run on Android
  before 12 instead of crashing; and two `java.util` SequencedCollection
  call sites (e.g. on the dashboard) that threw `NoSuchMethodError` on
  Android 26–34 are fixed.

## [0.1.4] - 2026-05-18

> 0.1.4 turns CruxCoach from a Kilter-catalog viewer into a small
> climbing-community-on-Nostr. You can now set your own climbs, share
> them with other CruxCoach users, see what others have set, pick a
> profile, and migrate your old Kilter-app data into the app.

### Added
- **Climb Creator** — set your own climbs on the board image, save
  drafts (with autosave), publish to other CruxCoach users via Nostr
  (Kind-30078), optionally push to your own Kilter account so they
  show up in the Kilter app too. Heatmap shows where popular
  hand/start/finish holds typically go for the current layout +
  angle. Frames are validated before publish.
- **Community climbs in BoardBrowser** — climbs other CruxCoach
  users have published appear next to the Kilter catalog. Origin
  filter chip lets you filter to CruxCoach / Kilter / All.
- **Setter detail page + setters list** — see who's been publishing
  in the community and browse their climbs. A community badge on
  each climb's detail screen links to the setter.
- **Edit my published climb** — load any climb you previously
  published into the Creator, edit, and re-publish. The Nostr d-tag
  stays stable so the original event is replaced, not duplicated.
  Kilter side does an UPDATE if previously synced there.
- **Live Nostr subscription for community climbs** — climbs
  published while you're online appear immediately, not after the
  next daily Blossom snapshot.
- **My-climbs filter** in BoardBrowser surfaces just your own
  published + draft climbs.
- **Nostr profile editor** in *Settings → Profile* — display name,
  picture, banner, NIP-05 identifier (with on-blur verification),
  Lightning address (with on-blur LNURL probe), and a markdown bio.
  Without this, your community climbs show up as `npub:<hex>...`.
- **Aurora migration** in *Settings → Migrate from Aurora* — import
  the JSON Aurora emails after a data-export request: ascents,
  attempts, circuits, and bid history land in your local logbook.
  Re-importing the same file is safe.
- **Auto-Note** (optional) — when you publish a community climb you
  can also fire a Kind-1 note to your relays announcing it. Off by
  default; editable template per climb.
- **Kilter publish (opt-in)** — *Settings → Kilter publish* toggles
  whether your community climbs are also pushed to Kilter. 6-hour
  retry worker drains transient failures. On-Kilter badge on the
  detail screen when a climb is synced to both surfaces.
- **Homewall support** — new 7-row Homewall layout is selectable in
  onboarding and via the size-picker.
- **Cloud-Backup now covers your own climbs** — v3 envelope includes
  published + draft climbs so they restore on a new device.

### Changed
- **Onboarding** auto-starts the board-database download the moment
  you reach that step.
- **Board-database import is noticeably faster on mid-range devices**
  — shared SQLite connection across chunks, WAL tuning, and a
  join-based normalisation pass.
- **Internal table renames** — board DB moved from the historical
  `aurora_*` prefix to plain plural names (`climbs`, `climb_stats`,
  …). Migration runs once on first launch; BLE class names lost
  their Aurora prefix to match.
- **Quality rating** in climb-detail accepts 1–5 stars (was 1–3)
  — Kilter migrated to a 5-star scale.
- **Detail-screen + Logbook toolbars** cleaned up — redundant
  titles dropped, overflow menu consolidated so the top bar doesn't
  overflow on narrow screens.
- **Mirror toggle moved into the climb-detail ⋮ overflow menu** — it
  was a full-width centered button between the stats and the board
  image; it's now the first item in the overflow, reclaiming that
  vertical band on every climb-detail view.

### Fixed
- **Cloud-backup deletion now sticks across devices** — pre-fix,
  tapping *Delete remote backups* could silently leave a
  recoverable copy on the index servers, because some don't honour
  the standard deletion event for replaceable items: a fresh
  restore on a new device would still find and import the backup.
  CruxCoach now also publishes a deletion marker that every relay
  must honour, so the next restore returns "no backup found"
  regardless of how thoroughly the storage servers complied. The
  confirm-dialog copy was reworded to reflect that the marker is
  the privacy guarantee and a partial storage-server result (e.g.
  1/2) is no longer presented as a security caveat. Transient
  DELETE timeouts on storage servers retry once.
- **Climb detail screen now picks the right physical board for
  every climb** — Aurora-imported climbs and any cross-board
  community climb (Homewall climb on an Original-12×12 user, a
  cropped sub-route whose extent exceeds the user's smaller
  variant, etc.) now render against a board whose edges actually
  contain the climb's holds. Pre-fix the renderer always used the
  user's Settings board, which clipped start + finish holds off
  the canvas for cross-board entries and used coordinate edges
  tuned for the wrong physical wall.
- **Climb detail screen no longer opens the wrong climb when
  navigating from Setter pages** — pre-fix tapping a climb on a
  setter's profile silently routed to the *first* climb of
  whatever browser/logbook list was last open, because the pager
  inherited stale list context. The detail screen now drops to a
  single-page render of the actual tapped climb when the cached
  list is no longer relevant.
- **Drafts no longer present as published in the detail screen** —
  Aurora-imported drafts (and any other never-published row)
  used to show the "CruxCoach community" provenance chip and
  offer "Veröffentlichung löschen" as the delete action — which
  failed because there was no Nostr event to tombstone. The
  chip now only appears for climbs that actually reached a
  relay, and the delete menu routes drafts to a local-only
  delete that succeeds and matches the action label.
- **Cloud-backup restore shows progress instead of freezing** —
  a fresh-install restore blocks on the board-database
  download to avoid a SQLite race; the dialog used to look like
  a hard freeze for the 1–3 minutes that took. It now shows a
  spinner with explicit "waiting for board-database download"
  and "restoring backup" phase copy.
- **Auto-backup interval finally persists across cold restarts** —
  previously, the daily / weekly cadence you picked could silently
  revert to whatever the board-sync was on (or disappear entirely
  if board-sync was on Manual).
- **Onboarding and Aurora-migration screens recover from internal
  errors** — instead of throwing you back to a fresh-install state.
- **Stuck "logging in" / "importing" spinners** when a backend call
  threw transiently — the spinner clears, an error surfaces, and
  the user can retry.
- **Aurora import survives bad rows** — a single malformed entry
  no longer rolls back the whole import; oversized files are refused
  with a clear message instead of crashing the import.
- **Community-climb sync queue** — if an incoming climb temporarily
  fails to save (disk pressure, lock contention), it's parked in a
  durable retry queue and re-imported on the next start instead of
  being lost.
- **Profile metadata stays correct on slow relays** — the in-app
  cache compares each incoming Kind-0 against the event's own
  timestamp, so older versions can't overwrite a newer one.
- **Tombstoned climbs propagate** — upstream-deleted climbs are
  marked `is_deleted=1` locally instead of being silently re-inserted
  on the next bulk import.
- **Cross-published climb deletion now actually hides the climb** —
  when you delete a community climb that was also pushed to your
  Kilter account, every other CruxCoach device used to keep the
  climb visible in BoardBrowser indefinitely. Three pre-fix gaps:
  (a) the daily catalog refresh kept re-introducing the row from
  Kilter's API, (b) the chunked Blossom bundle stripped tombstones
  before publishing them, and (c) the app-side delete handler
  silently no-op'd on rows whose local provenance was Kilter-flavoured.
  All three layers now treat the Nostr tombstone as the source of
  truth: an explicit delete propagates through the daily snapshot
  and through the live Nostr subscription within seconds.
- **Deleted climbs stay useful in your logbook** — the climb's name,
  grade, holds, and send-count are preserved on the device after the
  setter deletes; only the BoardBrowser visibility flips. Pre-fix a
  delete erased the metadata that the logbook still wanted to render
  for climbs you'd already attempted.
- **Live Nostr subscription doesn't flood the relay on cold start** —
  a fresh install now waits up to 30 s for the daily Blossom snapshot
  to arrive before opening the live subscription, so the relay only
  has to stream the ~24 h delta instead of all-of-history. Pre-fix
  the subscription opened first and the resulting WebSocket buffer
  blew up writer-lock contention against the bulk importer running
  in parallel.
- **Setter display names update when their profile changes** — the
  in-app Kind-0 cache now refreshes after a 30-minute TTL instead of
  pinning the first-seen snapshot forever. New display names land on
  the next setter-page open via a two-phase load (cached snapshot
  immediately, fresh fetch in the background).
- **CruxCoach setter-source filter shows community climbs first** —
  the BoardBrowser filter ran client-side over a sends-sorted SQL
  pagination, so low-send community climbs landed on page 50+ and
  were invisible without manual scroll. The filter now pre-narrows
  at the SQL level and orders by stat-quality.
- **CruxCoach metadata preserved across Kilter blob refreshes** —
  your Nostr provenance, frames-hash, sync-status, and
  Kilter-publish flags survive the daily catalog refresh.
- **Climb-creator UX** — empty-brush tap deletes the hold, drag-to-
  move works, V-scale slider has live validation, German climbing
  terms throughout, drafts re-open without showing autosave state.
- **Heatmap performance** — parsed frames cached + fast IntArray
  parser; no frame drops on layouts with hundreds of climbs.
- **Filters persist** — origin filter + "My climbs" toggle survive
  app restarts.
- **Setter usernames** — BoardBrowser uses an npub stub when the
  cached display name is missing instead of an empty label.
- **First launch after this update no longer looks frozen** — the
  one-time database preparation that runs once after updating now
  shows a clear "Preparing the climb database…" message with a
  keep-the-app-open hint instead of a bare spinner. The preparation
  itself is roughly 3× faster on slower devices, and it is atomic:
  if the app is closed mid-preparation it simply re-runs cleanly on
  the next launch — no data loss or corruption.

### Security
- **Every incoming community-climb event is signature-verified** —
  Quartz `Event.fromJson` recomputes the canonical event id +
  `verifySignature()` runs before persisting. Mirrors the existing
  pattern at NostrProfileManager / BlossomSyncManager / BackupRepository.
- **Author-uuid guard** — events whose d-tag prefix or content
  `pubkey_prefix` claims a different author than the signed pubkey
  are dropped; a UUID owned by author A cannot be overwritten by an
  event from author B (first-author wins).
- **Refresh-token revocation on logout / re-login** — both the
  re-login path and the one-time-import path now revoke the prior
  Keycloak refresh token server-side before clearing it locally,
  closing the 30-day stolen-credential window.
- **Manual backup-import pubkey binding** — importing a backup from
  a different Nostr key requires an explicit toggle with a persistent
  warning that imported climbs will publish under your current
  account if you republish. The default path hard-refuses the
  mismatch.
- **Climbs imported via backup can no longer be auto-republished
  under your active Kilter account** — the background retry worker
  is now scoped to the active Nostr identity.
- **Profile-editor NIP-05 + LNURL fetches bounded** — server
  responses capped at 64 KB and the LNURL probe refuses to follow
  redirects, so a hostile endpoint can't OOM the editor or redirect
  probes onto your LAN.
- **Kilter publish payload not logged in release builds** — debug
  logs that previously emitted the outgoing climb JSON (name,
  description, username) are stripped from release APKs via ProGuard.
- **Display name used on Kilter never falls back to email** — a
  resolution chain ensures your public Kilter handle is either your
  registered display name or a neutral placeholder, never the email
  you logged in with.

### Notes
- This is the first release that publishes user-authored climbs
  publicly on Nostr (when you tap *Publish* in the Climb Creator).
  Identity defaults to your existing CruxCoach Account key (same
  as encrypted cloud backup). Auto-Note Kind-1 + Kilter API push
  are both opt-in.
- The community-climb deletion path can remove a climb from
  CruxCoach + Nostr relays, but cannot remove it from Kilter —
  Kilter's API has no delete endpoint and enforces this for every
  client. The delete confirm-dialog warns you of this.
- `SECURITY.md` has been updated with the new attack surface:
  community-publishing chain, Kilter API self-account writes,
  Auto-Note Kind-1.

## [0.1.3] - 2026-04-26

### Added
- **Encrypted cloud backup** — opt-in during onboarding or later in Settings. Your climbing data is encrypted on your device and stored across multiple public servers (Nostr + Blossom). Only you can decrypt it.
- **Restore a backup on a new device** — during onboarding, choose "Restore backup" and import your CruxCoach Account key. CruxCoach briefly restarts and then pulls your data automatically.
- Delete remote backups from Settings — "Delete remote backups…" as an explicit destructive action, with a confirmation dialog and caveats spelled out. Local data is not touched.
- "What's new" upgrade dialog announces the encrypted-backups feature when you upgrade from a previous version (skipped on fresh installs and per-identity).
- Smarter BLE board connect — when only one Kilter Board is in range, CruxCoach connects automatically after a short scan. Two or more boards still show the picker.
- **Quick-Send mode** (Settings → Board → "Schnell-Senden") — when on, tapping the BLE icon in a climb's detail view runs the full macro: scan, auto-connect (or pick if multiple), send the climb, and disconnect — no manual connection sheet, no manual disconnect.
- Always-visible status line in *Settings → Encrypted cloud backup* covers all five states (no key / disabled / disabled-with-history / enabled-no-backup / enabled-with-last-sync), so the section never goes blank after a delete.
- Share via Zapstore — new QR code + shareable link in Settings → Share app, for pointing new users at the recommended app store.
- Copy buttons for the online-share URL, offline-share password, and offline-share download URL — no more retyping.
- Automatic NIP-65 relay discovery — CruxCoach now picks up the Nostr relays you've published as "yours" and uses them instead of just the three built-in defaults. Fully invisible, no settings to manage.
- **Prominent "save your account key" warning** wherever you enable Cloud-Backup (onboarding, *what's new*, settings) and on *Settings → CruxCoach Account*. The same key protects both your CruxCoach Account and your cloud backup, so saving it once covers both — without it, both are gone if you lose this device. *CruxCoach Account* is now the single canonical place to view, copy, and confirm "I've saved my key".
- **Backup-frequency picker in onboarding + What's new** — pick *manual* / *daily* / *weekly* right when you enable Cloud-Backup, no need to go through Settings afterwards.

### Changed
- Onboarding redesigned — down from five steps to three: welcome + board-database download in one screen, privacy + backup in one coherent screen, Kilter import as an optional last step with a prominent "Skip" button.
- Backup-error messages are now localized end-to-end (German + English). Pre-fix the snackbar said *"Backup fehlgeschlagen: Blob upload failed on all 2 servers"* — mixed locale; now you see a clean message in your locale regardless of which step failed.
- Delete-remote dialog reports per-leg outcomes in your locale instead of English diagnostic strings.
- Default Blossom servers swapped to a verified-working pair: `blossom.primal.net` + `nostr.download` (replacing `blossom.nostr.build`, which deterministically rejects encrypted blobs because of its image-only MIME policy).
- BLE Auto-Disconnect + Pause-Timer settings simplified — preset chips removed; the duration stepper is now the single source of truth and reaches every value the chips used to offer plus the in-betweens (e.g. 1 m 47 s).
- "Bildschirm anlassen" toggle moved into the Anzeige (Display) section where it thematically belongs.
- All-locale dates throughout — *last sync* / onboarding board-sync timestamps now follow the system locale (`25.04.26, 14:32` in German, `4/25/26, 2:32 PM` in English) instead of the hardcoded German format.
- *SyncInterval* chips, the *Board model* dialog, and the board-sync inline card no longer show hardcoded German labels in English locale.
- Share buttons renamed for consistency: "Share online", "Share offline", "Share via Zapstore", "Share via apps".
- The backup feature is now called *Encrypted cloud backup* / *Verschlüsseltes Cloud-Backup* throughout the UI (settings, onboarding, "what's new" dialog, error messages, restore + delete-remote flows). The underlying tech (Nostr + Blossom) is named explicitly in a single concise *how does this work* line in Settings, instead of bleeding through every status string. No functional change — same encryption, same servers, friendlier vocabulary for non-Nostr users.
- Backup default is now **manual** when you enable the feature for the first time (during onboarding or via the "what's new" dialog). No automatic first backup, no scheduled background runs. You start the first backup yourself via *Settings → Back up now*, and choose a daily/weekly cadence there if you want one. Existing users on a daily/weekly schedule keep their setting.

### Fixed
- **Empty BoardBrowser after an interrupted onboarding** — if a process kill (e.g. an Amber-pair restart while the board database was still importing) interrupted the import mid-flight, the next app start now detects the half-imported state and runs a recovery sync automatically. Pre-fix, the BoardBrowser would show zero holds until you manually tapped *Sync now*.
- Backup pipeline is now serialized — periodic and manual *Jetzt sichern* runs can no longer race and orphan a Blossom blob or mis-target the cleanup delete.
- *Backup gefunden* but restore immediately fails: pre-flight HEAD probe in *Backup wiederherstellen* checks that at least one Blossom server still holds the encrypted content before showing the confirm dialog. If every server reports the blob missing (e.g. after a previous opt-out), the snackbar explains it instead of showing a generic restore-failed.
- Restore reliability under slow relays — the backup-pointer fetch now keeps the events that arrived before a slow third relay timed out, instead of dropping all of them. Timeout raised from 10 s to 30 s.
- Process-wide Nostr cache no longer swallows the just-published backup pointer / key event when a foreground subscription saw it first — restore queries bypass the dedup cache (same fix applies to the profile-metadata refresh).
- Restore could destructively replace the backup encryption key under transient relay errors (orphaning the existing blob). Auto-regeneration is now blocked when this device has any prior backup history; you'll see *"Verschlüsselungs-Schlüssel-Event konnte nicht von den Relays geladen werden — bitte erneut versuchen"* and the existing backup stays intact.
- Background-backup retry storms with Amber + auto-approve disabled — the worker now distinguishes coroutine cancellation from programming bugs, and DataStore failures route to retry instead of permanent failure.
- Amber sign attempts no longer hang the app forever when Amber is uninstalled mid-flight — the suspended sign call is unblocked with an empty response, and you get a real error instead of a frozen progress indicator.
- *Remote-Backups löschen* now correctly counts an HTTP 404 from a Blossom server as success (the server doesn't have the blob → goal achieved) instead of confusing "1 von 2 Servern" reports when one server never accepted the upload to begin with.
- Slow-loris HTTP timeouts: every Nostr / updater HTTP client now has a hard wall-clock cap (60 s call timeout) on top of the per-segment timeouts.
- App-startup race where one failing background step (board sync, Kilter sync) skipped the rest of the chain — each step now runs independently.
- BLE Auto-Disconnect + Pause-Timer settings no longer show stale German preset labels on English locale.

### Security
- Backup pointer + key publish failures can no longer be silently stamped as success: if zero relays accept, the backup explicitly fails with a retryable error, the local *previousBlobSha256* stays unchanged, and the previous blob is **not** deleted — so a transient relay outage can never leave you with a backup pointer that no relay holds.
- Backup ciphertext upload now sends BUD-06 headers (`X-SHA-256`, `X-Content-Length`, `X-Content-Type`) — content-addressed identity is asserted at every Blossom server, not just at our end.
- Per-relay outcomes (success / OK-false-with-reason / timeout / connection-failure) are now logged separately so a 1-of-3-acked outcome has a per-relay explanation in `logcat` instead of looking identical to a real 2/3 failure.
- D-tag derivation is serialized — concurrent first-time derivers can no longer fan out into two Amber approval prompts for what's documented as "at most once per identifier+install".
- Identity switch (key import, switch-to-Amber, switch-to-local) now cancels any in-flight backup worker before swapping the signer, so a periodic run can never finish under the old identity and write into the new identity's data store.
- Forgejo CI now runs the unit-test suite before every release build — a regression in `BackupPointer.validateOrThrow`, the NIP-65 relay-cap, or the key-import format detection hard-stops the release.

### Notes
- After restoring a backup on a new device, you need to log in to your Kilter account once more in Settings. Kilter tokens are intentionally not part of the backup so a leaked Nostr key can't also hand over your Kilter account.
- The keep-screen-on toggle is now under *Anzeige* in Settings, not *Board-Einstellungen* — the behavior didn't change, only its location.
- Fresh-install users with no `Kind 10063` Blossom server list now have two working defaults (`blossom.primal.net` + `nostr.download`) instead of the previous primal-only effective coverage. Encrypted backups land on both.

## [0.1.2] - 2026-04-22

### Added
- In-app auto-updater — checks for new versions and walks you through install (automatically turned off when you installed CruxCoach through Zapstore, which handles updates itself)
- Notification reliability setup — guides you through Android's battery and autostart settings so messages from the developer and sync updates arrive reliably even after the app has been closed for a while
- App-share QR code in Settings — let nearby climbers scan a QR code to download the app

### Changed
- Receiving a board database from another climber's sharing hotspot now asks for confirmation and shows the source before importing, so you can't accidentally replace your climbs
- Board database updates no longer briefly freeze the app while they finish

### Fixed
- Kilter sync could mark the wrong ascents as synced when you logged several climbs in quick succession
- Nostr sync could forget recently-synced messages under heavy network activity
- Outgoing Nostr messages could stay stuck as "pending" after the network connection dropped
- More stable Bluetooth connection to the Kilter Board during long climbing sessions
- Board database import on older devices occasionally failed with a "database is locked" error
- Board browser could become slow after a board database update was interrupted — the speed-up indexes now repair themselves automatically on app start
- The version number shown in Settings is now always correct
- Hold heatmap on the board image is now clearly visible again, and the personal heatmap correctly shows your climbs
- Activity matrix in the logbook statistics is scrollable again
- Heatmap section moved to the bottom of the statistics sheet so primary stats are visible first
- Default foot-hold LED color now shows a readable name ("Mint Green") instead of "Custom"
- Auto-updater signature check is more robust across Android versions
- Auto-updater no longer gets blocked for 24 hours after a transient network error
- Local app-share hotspot now waits until its IP address is bound before reporting "ready"

### Security
- Downloaded board databases are now cryptographically verified and size-limited — a malicious server can't feed you tampered or oversized data
- Importing a backup file now rejects tampered or malformed data before it can corrupt your personal database
- Import links (`cruxcoach://import-board-db`) only work when they point to a device on your local network — they can't be abused by a website
- The local app-share mini-server only listens while you're actively sharing; no open ports at other times
- Notifications can only open a fixed list of app screens — other apps can't use fake notifications to slip you into sensitive areas
- Encrypted direct messages are only processed when they come from the developer account — strangers can't spoof bug-report responses
- Disconnecting your Kilter account now also logs you out on Kilter's server, and your Kilter login token is excluded from Android's system backups
- Lightning addresses in Nostr profiles are only trusted after signature verification — can't be spoofed by a relay
- The screen for entering your Nostr private key (nsec) now blocks screenshots and screen recording
- The password for local sharing hotspots now uses a cryptographically strong random source
- Build tooling is now cryptographically pinned to prevent supply-chain tampering during builds
- The update-download confirmation prompt only opens when there actually is a pending update — other apps on your phone can no longer trick CruxCoach into showing fake update dialogs

## [0.1.1] - 2026-04-16

### Added
- Move count for boulders, frame count for routes in browse and detail views
- Detect already-imported board database during onboarding (skips download)
- VPN and mobile data warning on local app share screen
- APK downloads on Codeberg releases page

### Fixed
- Local app share — receiving device can now import the shared climb database
- Progress bar stuck at 0% during initial board data import
- Download progress jumping back and forth in status banner
- Import crashes on older devices with large databases
- Splash logo not visible in light mode

### Changed
- Consistent "Kilter Board" branding in README and Zapstore listing

## [0.1.0] - 2026-04-14

### Added
- Browse 85,000+ climbs with filters for grade, angle, quality, moves, and setter
- BLE board control — light up holds on your Kilter Board
- Custom LED colors for start, hand, foot, and top holds
- Log ascents with grade opinions, attempts, and notes
- Kilter logbook import from your Kilter account
- Hold Search — tap holds on the board to find climbs that use them
- Heatmap — visualize hold popularity by type, sends, or all climbs
- Climb lists — favorites, projects, custom lists
- Nearby Sharing — share climbs with nearby CruxCoach users over Bluetooth
- Session and rest timer with auto-start after logging
- Statistics — grade progression, difficulty trends, favorite angles
- Data export/import as JSON backup
- Decentralized identity via Nostr — no email, no password, no central server
- All personal data encrypted locally with SQLCipher
- Bug reports and feature requests via encrypted Nostr DMs
