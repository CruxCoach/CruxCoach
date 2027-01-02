# CruxCoach 0.2.6 — 2027-01-02

This release brings the CruxCoach community into the app and shows several routes on a Quantum wall,
told apart by colour. It also fixes 0.2.5 and makes logs at different angles count the way the board
makers' apps count them.

## Highlights
- **The community in the app.** Main menu → Community: "Join" leads through the rules and a nickname
  to the rooms, without a second app. Rooms, forums and threads with reactions, mentions and unread
  counts, pictures and files, and direct messages with up to eight others. An `@` suggests who is in
  the room, a tap on a name in a message opens that person, and the number of members lists
  everyone. The room list and recent messages are kept on the phone and show offline too. The
  community gets an account of its own, separate from your public CruxCoach profile; if CruxCoach
  signs with Amber, you can join with that account instead. "Already a member?" takes it too, or the
  key you exported from the Buzz app.
- **Search and notifications.** Search finds messages, rooms and people. Notifications work without
  Google services, for mentions, replies and direct messages: in the background the app asks about
  every 15 minutes, so they can be late, and there are none with Amber. Each room has a level (all
  messages, mentions and replies, or muted), and a bell follows a thread or keeps it quiet; these
  choices stay on this phone.
- **Nothing lost, less waiting.** Rooms and threads open where you left them, and text you did not
  send stays. A message you send is on screen at once and gets a tick once the server has stored it.
  The community signs in again moments after the network is back, direct messages show their newest
  message, and while CruxCoach is open a mention or reply in another room notifies within about two
  seconds.
- **What the community server sees.** Nothing is end-to-end encrypted: the server's operator can
  read everything, private rooms and direct messages included. Any member with the link to a picture
  or file can open it. Deleting only hides a message. Message and people search runs on the server,
  so it sees what you search for.
- **Quantum: several routes by colour.** Every route on the wall is a dot in its colour above
  the buttons of a climb's page; a tap lists them with the time they stay lit. The lamp shows the colour your
  climb will get, and the plus lights it next to the others, up to four routes. When another route
  holds a hold your climb needs, or the wall is full, the climb waits and lights by itself once the
  holds are free, also after you left the page, for up to 30 minutes. Experimental, not yet tried on
  a real board.
- **Several climbs at once on the other boards.** The plus above the lamp lights the next climb beside
  the one on the wall if they share no hold, each in one colour with its start and top marked. List and
  swipe show only climbs that fit. Tried with a simulated board, not yet on a real wall.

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
  another climb replaces it unless the plus is on, and swiping to the next climb takes the lit route
  along. "Clear wall" in the list of routes also turns off one somebody left behind. Disconnecting
  turns your route off. START and TOP are written at the holds.
- **Connect and light in one tap.** "Connect" on a climb's page lights the climb once the board is
  connected.
- **Your own names for boards.** The pencil in the connection sheet names a board, so two boards with the
  same Bluetooth name can be told apart, and sets what type of board it is. The app remembers up to ten
  boards per manufacturer and asks before it switches. Names stay on your phone. Not yet tried on a real
  board.
- **Several Kilter boards in one gym.** The list calls each board by its layout and size instead of a
  number, from Kilter's gym list by serial number. Only for boards whose gym has entered the number, about
  three quarters of that list. Not yet tried on a real board.
- **Shiny Wall and Quantum boards show their type** in the list: Shiny Wall from its Bluetooth name, a
  Quantum Belay Board too, other Quantum models once they were connected. Other brands say nothing about
  their type, so the list shows only the brand until you choose one with the pencil. Not yet tried on a
  real board.
- **A warning for the wrong board.** The list marks the boards that differ from your setting, the connection
  sheet warns, and a bar stays above the climb list, on the climb page and in the playlist player while the
  wrong board is connected. Starting a playlist no longer connects on its own to a board known not to fit.
  A board with a serial number is listed only once, and three bars show how near it is.
- **Sort by grade, by name or by "Not climbed for long"** in the board browser. The last one starts with
  climbs you never logged at this angle, then the ones you climbed longest ago.
- **Quantum: start and finish holds in colour.** Start holds light white and finish holds red on the
  board when only your climb is lit, as in the board's own app, which lights starts green. White
  stands out against the green of the first layer and matches the climb picture. Experimental, not
  yet tried on a real board.
- **Strength comparison from published data.** Finger strength and weighted pull-ups are compared with
  data from Power Company Climbing and Lattice Training, for men and women separately. Instead of one
  "typical" grade the app shows the range of grades where a value is common, and how much strength
  explains: finger strength about half of the differences in grade, pull-up strength about a third.
- **Beta videos as links.** The list under a climb shows name, provider and angle without preview
  pictures, most of which no longer loaded. The app no longer asks picture servers for them. About 4,000
  new links for Kilter climbs come with the catalogue.

## Fixes
- **Shiny Wall routes light in the right colours.** 0.2.5 sent the wrong role codes, so a real
  wall showed starts as hands, hands as tops, and no feet or tops. The codes now match those of Shiny
  Wall's own app; not yet tried on a real wall.
- **Shiny Wall pictures in Shiny Wall's colours.** Start red, hand cyan, foot magenta, top yellow,
  as in Shiny Wall's own app.
- **Quantum: the next climb replaces your previous one.** If they share holds, Light now swaps
  your own previous climb out instead of refusing.
- **Quantum picture colours.** Start white, hand blue, top red, foot orange: none of them is the
  colour of a route on the wall, so a climb's start no longer looks like another route. A thin dark
  edge keeps every hold ring visible on light board pictures.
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
- On Android 15 the background check for notifications could run while Android held the app's
  network back, and then brought nothing. It now waits for a network.
- Climb pages and lists no longer take up to half a minute to load once you have used "Share with board
  apps".
- The nearby banner shows the grade of every climb it names, for the angle on the board, also when you or
  another board app sent it.
- More than half of the Kilter routes opened without holds and without play buttons. They now show their holds
  and play.
- A mirrored climb stays mirrored when you pick another angle.
- Text search and hold search in the board browser work together with every other filter.
- The coach suggests an open project per angle: a send at an easier angle no longer hides it.
- Dates and times follow the app language everywhere.
- Connecting to a board that is switched off or out of reach ends with "Connection failed" instead of
  stopping without a word.
- A draft you save or a climb you publish while catalogues load waits for them, also after you leave the
  editor, and is no longer lost.
- After an export the message says how many entries the file holds. Training, body and nutrition data are
  in the JSON backup only.
- A climb counts as sent only once the board has confirmed it over Bluetooth. After a failed connection
  the next search starts at once.
- The climb list and the logbook keep their place, and your own and community climbs show the same grade
  in the list and on their page.
- The coach plans no hangs with an injured wrist or elbow and no pull-ups with an injured elbow, and says
  so first when you chose finger training. An injury no longer brings one-arm exercises above your level.
- Finger strength reads the same on every training page, and after a hard day the nutrients add up to the
  energy target.
- "Share offline" works with many catalogues also on a phone with little memory, where it could end the
  app. The file is about half as large. Gyms and walls you receive no longer replace your own newer
  details.
- After you restore an online backup, the next one replaces the old file on the servers. The update page
  says why an update was refused.
- At a large font words no longer break without a hyphen, and many labels and buttons are no longer cut
  off. The keyboard no longer covers the buttons of a dialog.
- Shared images of the year in review name no day when "Show exact dates" is off.
- The hold check of the board size lights your climb again afterwards. The editor uses the colours of your
  board.
- Search, sorting, filter counts and hold search in the board browser are much faster on large catalogues,
  above all on older phones.
- Every grade has one colour in the list, on the climb page and in the logbook. A deleted draft leaves "My
  climbs" at once.
- A board session without a logged climb counts as a climbing day only from 15 minutes on.
- In a playlist the same climb at two angles counts as two problems, and a send at one angle keeps the
  other.
- The climb editor asks before unsaved changes go, and your own draft can be saved as a draft again.
- Unsaved work in the climb editor is still there when Android ends the app in the background.
- A climb you move to another angle is no longer listed at the old one.
- The app uses far less battery while nothing happens, on screen and in the background.
- Logs from a file or a restored backup get their missing grades at once from the catalogues on the
  phone.
- With the keyboard open, searches show their results, also at a large font.
- An easy set no longer lowers a strength value; every page shows the same number.
- Timed board sessions are part of the file export and import.

## Compatibility
CruxCoach 0.2.6 requires Android 9 or newer, like 0.2.5, and works without Google services. It
updates 0.2.5 in place, and backups from 0.2.5 restore in 0.2.6. The community asks for no new
permission. With Amber, or with a key brought from the Buzz app, the community account reaches
another phone only through "Back up community account"; with Amber the app reminds you of it.
