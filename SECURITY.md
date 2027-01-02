# Security Policy

## Reporting a Vulnerability

If you discover a security vulnerability in CruxCoach, please report it responsibly. **Do not open a public issue.**

### How to Report

Send an encrypted Nostr DM (NIP-17) to the developer pubkey:

```
e75a185c019d09049d5fcb0e29a2cc9bfd016ec0f6d892fc98f6ffe0181a480d
```

Alternatively, open an issue on the [GitHub repository](https://github.com/CruxCoach/CruxCoach/issues) that only asks for a private contact, **without any vulnerability details**; the maintainer will follow up privately. The Codeberg repository is a release mirror; please do not file reports there.

### What to Include

- Description of the vulnerability
- Steps to reproduce
- Affected versions (if known)
- Potential impact

### What to Expect

This is a solo-maintained project. I'll do my best to respond promptly, but cannot guarantee specific timelines. Critical issues (key exposure, data leaks) will be prioritized.

### Scope

The following are in scope:

- SQLCipher encryption bypass or key leakage
- Nostr private key exposure
- BLE protocol vulnerabilities that could affect connected devices
- Data exfiltration via backup, export, or sync
- Android component exposure (exported activities, content providers)
- **Community-publishing chain (0.1.4+)** — Climb Creator, Kind-30078
  community-climb events, Kind-1 Auto-Note announcements, and the Kilter
  API self-account write path. In particular: signature/identity
  spoofing of other users' published climbs; bypass of the
  one-author-per-uuid guard on incoming events; injection or replay
  attacks on the Auto-Note Kind-1 template; Kilter access-token leakage
  from `KilterApiClient` or its retry worker; abuse vectors that let an
  attacker forge or modify a community climb under another user's
  identity.

The following are out of scope:

- Vulnerabilities requiring physical device access with USB debugging enabled
- Social engineering attacks
- Denial of service against Nostr relays (not our infrastructure)
- Issues in third-party dependencies (report these upstream, but let us know)
- Spam / abuse of public Nostr relays at the protocol layer (relay
  operators' responsibility); but client-side amplification or
  rate-limit-bypass bugs in CruxCoach are in scope.

---

## Security Architecture

### Data at Rest
- Personal records (including climb logbook and body stats): **SQLCipher** with AES-256; database key material protected by Android Keystore
- Nostr private key: **EncryptedSharedPreferences** (AES-256-GCM, key in Android Keystore)
- BoardDB: unencrypted catalogue and community content **plus local climb drafts**. Do not treat the complete database as a public export; LAN sharing must apply the exclusions in [LocalShareSchema](androidApp/src/main/java/com/cruxcoach/android/data/LocalShareSchema.kt).

### Data in Transit
- Nostr direct messages: NIP-17 encryption. Community publications are public signed events; private backup uses the separate envelope below.
- Board DB updates: content-addressed via SHA-256 (Blossom protocol)
- Board-hardware BLE communication: unencrypted (inherent to the controller protocol)
- Shared-session queue commands: unbonded BLE GATT. The host explicitly chooses
  whether each session stays local or is published. Published sessions are open
  to nearby compatible clients; `JOIN` establishes protocol state but is not
  cryptographic authentication.

### Backup Exclusions
- SQLCipher key material is excluded from Android cloud backup and device transfer
- Nostr keys are excluded from backup
- The community account key is excluded from backup and device transfer

### Encrypted Cloud Backup (FEAT-002, 0.1.3+)

Implementation references: [BackupRepository](androidApp/src/main/java/com/cruxcoach/android/nostr/backup/BackupRepository.kt), [BackupCrypto](androidApp/src/main/java/com/cruxcoach/android/nostr/backup/BackupCrypto.kt), and [DTagDeriver](androidApp/src/main/java/com/cruxcoach/android/nostr/backup/DTagDeriver.kt). See also the [storage overview](docs/en/CORE_CONCEPTS.md#local-first-storage-and-sync).

- **Opt-in only.** Off by default; enabled per-identity via the onboarding flow, the *what's new* upgrade dialog, or *Settings → Encrypted cloud backup*.
- **Three-layer envelope, all gated by your Nostr key:**
  1. *Blob* — `gzip(structured JSON export)` encrypted with a random 32-byte data key, reused across backups until replaced, via **AES-256-GCM**, uploaded to [Blossom](https://github.com/hzrd149/blossom) storage servers (SHA-256 content-addressed, BUD-06 headers). The plaintext dataKey never reaches a server; its encrypted wrap does.
  2. *Backup pointer* — Kind-30078 (NIP-78 replaceable parameterized) Nostr event signed by your key. Content is NIP-44-v2-self-encrypted JSON listing the blob's SHA-256 and the Blossom servers holding it. d-tag derived for the `cruxcoach/backup/v1` identifier, not the literal identifier. Published to your NIP-65 write-relays.
  3. *DataKey wrap* — Kind-30078 Nostr event signed by your key. Content is NIP-44-v2-self-encrypted, holding the dataKey hex. d-tag derived for the `cruxcoach/key/v1` identifier, not the literal identifier.
- **NIP-44 v2 envelope.** Per-conversation key derived from ECDH(nsec, recipient pubkey) → HKDF-SHA-256 → ChaCha20 stream cipher + HMAC-SHA-256 (encrypt-then-MAC). For *self-encryption* the recipient is the user's own pubkey, so only the holder of the same nsec can re-derive the shared secret and decrypt the wrapped dataKey.
- **Only your Nostr private key unlocks the chain.** Restore on a new device fetches both events from relays, NIP-44-decrypts them to recover (pointer, dataKey), downloads the blob from any listed Blossom server, verifies SHA-256, and AES-256-GCM-decrypts. No additional password, no server-side decryption help.
- **Remote persistence is one-way.** Cloud backups survive every local-only action — app uninstall, *Clear app data*, identity switch (Local ↔ Amber), board-data deletion. The only path that touches remote is *Settings → Delete remote backups…*, gated by an explicit confirmation dialog with caveats spelled out.
- **No backdoor.** The maintainer cannot decrypt your backup, recover your key, or access your account by any technical means built into the app.

### Community Publishing (FEAT-003, 0.1.4+)
- **Opt-in publish.** Climbs you create in the Climb Creator are public on
  Nostr only when you tap *Publish*. Drafts and unpublished work stay
  local. Auto-Note Kind-1 announcements are off by default; toggle in
  *Settings → Climb Creator*. Kilter API push is off by default; toggle
  in *Settings → Kilter publish*.
- **Identity.** Community-climb events are signed with your existing
  CruxCoach Account key (the same key used for cloud backup). Once
  published, an event with that signature on a relay is permanent —
  relays do not delete on request.
- **Ingest is verified.** Every incoming Kind-30078 community-climb event
  is parsed via Quartz `Event.fromJson` and rejected unless both
  `verifySignature()` and `verifyId()` pass. The latter recomputes the
  canonical event id and binds the signature to the event body. Events whose
  d-tag prefix or content `pubkey_prefix` field claims a different author
  than the signed pubkey are dropped. A uuid already owned by author A
  cannot be overwritten by an event from author B (first-author wins).
  Without these guards a relay (or MITM on a non-TLS connection) could
  spoof events under any pubkey or clobber legitimate climbs.
- **Kilter API push.** When enabled, the CruxCoach app authenticates to
  the Kilter API with the user's own Kilter credentials and submits the
  climb as if the user did it from the Kilter app. The access token is
  held in `EncryptedSharedPreferences` (Android Keystore-backed). Push
  failures retry on a 6-hour periodic worker; the token is refreshed on
  401/expired-token responses.

### Community Client and Account
- **In every build.** Release builds include the in-app community client
  (*Settings → Community*); before, it was in feature and development builds
  only. Nothing reaches the community server before the user joins or signs
  in there.
- **A second key, apart from the CruxCoach Account key.** The in-app
  community client (Buzz, community.cruxcoach.org) signs with its own
  community account by default, so the community does not learn the
  public profile, zaps or shared climbs of a member.
  - With the app's own key it is derived:
    `HKDF-SHA256(ikm = app secret key, salt = "cruxcoach-community-key",
    info = "v1")`. An output that is no valid secp256k1 key is not
    reduced; the next try uses info `v1|1`, `v1|2`, and so on. Until the
    server confirmed it as a member (an accepted invite or a sign-in), it
    follows the app key, so restoring the app key brings the same
    community account back; after that it stays, whatever happens to the
    app key.
  - With Amber it is random, because Amber does not hand out key material.
    It is not part of the encrypted cloud backup; its way to another phone
    is the export below.
  - A key brought from the Buzz app ("Already a member?") replaces it, and
    only while it is no member.
  - A replaced key is never deleted (only "Remove from device" deletes
    keys, see below): it stays among the earlier keys in the
    same file, because an admin may have added it as a member without this
    device knowing. Own key and earlier keys are written in one commit.
    "Try an earlier key" takes them back one by one; the key derived from
    the current app key stays derived, any other key taken back stays until
    the app key changes. An invite is always claimed with the derived key,
    not with a key taken back, so a new membership belongs to the key a
    restored app key brings back.
- **Storage.** EncryptedSharedPreferences (`community_account_secure`,
  AES-256-GCM, key in Android Keystore), excluded from cloud backup and
  device transfer. Importing another app key, switching to Amber and
  deleting the local key never touch a key that is a member; a derived key
  that is not yet one follows the app key, as above. A stored key that
  cannot be read is an error and is never replaced.
- **No link through public relays.** The app never asks public relays about
  the community key; the first community profile holds only the name the
  user types. Using the CruxCoach identity instead is an explicit switch
  that warns that the link cannot be undone.
- **Export.** By default as ncryptsec (NIP-49) with a password of at least
  8 characters. As a plain nsec only after an extra tap, because the Buzz
  app reads nothing else. Both appear only in dialogs that block
  screenshots; the copy is marked sensitive and cleared after 60 seconds,
  or, if the app was in the background then (Android hides the clipboard
  from it), as soon as a community screen or the key dialog is in front
  again, if the clipboard still holds the key; this also holds after
  Android ended the app meanwhile. A key brought into the import field
  from the clipboard (the Paste button, or a paste from the text menu or
  keyboard) leaves it once it is taken or the dialog closes. The clipboard
  is read only then, and only if it holds plain text.
  Nothing is written to a file.
- **Joining without a link.** "Join" reads the community's current public
  invite from `https://community.cruxcoach.org/join` with an HTTP client of
  its own: it follows no redirect, keeps no cookies, speaks https only and
  accepts only a 302 to exactly `https://<host>/invite/v2.<43 base64url>`
  of the same host (or 503, paused). The invite code lives only in the view
  model's memory: never in saved state, preferences, logs, crash reports or
  error texts (`CommunityInvite.toString` hides it). Nothing is sent before
  the tap.
- **Invite links.** In release builds `https://community.cruxcoach.org/invite/<code>`
  opens the website, where the web join flow works; in the app, *Settings →
  Community → Join* works without a link. The community server serves no
  `assetlinks.json` yet, and on Android 11 and older the system verifies the
  app's App Links only if every web host in the manifest serves one, so an
  unverified community link in the release manifest would stop the verified
  `cruxcoach.org` `/c/` and `/l/` links from opening the app. Once the server
  serves `assetlinks.json`, the filter moves to the main manifest with
  `autoVerify`. Until then only debug and feature builds declare it (debug
  manifest, not verified). Wherever a link reaches `MainActivity`, also sent
  explicitly by another app, the app takes only an exact invite of its own
  community (https, that host, `/invite/<code>`, no query, fragment or
  credentials), keeps the code in memory like the join pass
  (`CommunityInviteInbox`, never in the navigation route or saved state) and
  only opens Community: nothing is sent before "Join".
- **Offline cache.** The last room list, the profiles shown and, per room,
  forum topic and thread, the newest messages loaded (at most 200 of the last
  30 days, with their reactions, edits and deletions) are kept as the relay
  sent them in one SQLCipher file per community key
  (`cruxcoach_community_<16 hex of that key>.db`), keyed from the database
  master key with its own HKDF label and the community key as salt. No media,
  no read state, and not the messages on their way (the outbox). Private
  rooms' messages are cached too, because the file is encrypted.
- **Unsent drafts.** The same file keeps what the user wrote in a composer
  and has not sent: one draft per room, DM, thread and forum topic, with its
  text, the people picked by `@` (their key and name) and when it last
  changed. Not attachments (pictures and files picked still go when the
  screen is closed) and not a new forum topic. A change reaches the file
  within about half a second, and at once when the app goes to the
  background or the community client closes. A draft goes when Send takes
  its message, when its field is emptied (or holds only blanks), and when
  another key or community opens the file. A room's or DM's drafts go, with
  those of its threads and topics, when the user leaves the room in the app,
  and when a room list the relay answered no longer has the user in it (left
  on another device, or removed), also while the room stays listed as open;
  a room list from the cache (offline) takes none, and neither does one
  that holds none of the user's memberships (it may come from a relay
  error), as many as the app asks for (500, it may be cut off), or one
  whose connection dropped and came back before it ended. When the
  file opens and with every change, only the newest drafts of the last 30
  days stay, at most 100 and 1,000,000 characters together. One longer
  than 100,000 characters is never written: it stays in memory until the
  app or the community client ends, and its older text leaves the file. A
  schema change or a corrupt file loses the drafts with the cache. Logs
  never hold their text.
- **Search.** Message and people search runs on the community's server,
  which sees the words searched, the room or DM a search is limited to (one
  started from a room's or a DM's magnifier), who searched and when. The term
  goes there signed with the community key (NIP-98): `POST /query` with a
  NIP-50 filter for messages, `POST /profiles/search` for people; the edits
  and deletions of a page of results are then asked for by the rooms and ids
  found. A changed text waits for a pause in typing (0.3 s, at least 2
  characters); another scope, the room chip's "x" or "Retry" search at once.
  The search screen says so in one line. Rooms are searched on the phone.
  Offline, messages are searched in the offline cache and the people this
  phone knows, and nothing is sent; when the connection returns, a term still
  in the search field is searched on the server. The term lives only in the
  screen's memory: never in saved state, preferences or logs.
- **Leaving and removing.** "Leave community" sends the NIP-43 leave
  (kind 28936) and then removes the community from the device. "Remove from
  device" deletes the community keys (own and earlier), read state,
  favourites, notification levels, followed and quiet threads, hidden people,
  the offline cache of every community
  key (with the unsent drafts) and the joined community on this
  phone; the account on the server stays, and so does the identity choice,
  so a join with the CruxCoach identity does not make a second account.
  Both confirmations say when a key does not come back (random, imported
  or earlier keys without a backup, whatever the mode); the backup is
  offered whenever an own key exists.
- **Notifications.** With the switch on (default), the notification worker
  connects every 15 minutes while the app is not on screen, and once each at
  about 1, 3 and 8 minutes after the app left the screen, and signs in with
  the community key on this phone (never Amber). A regular check waits at
  least 10 minutes after the last regular one and a minute after a follow-up;
  a follow-up waits a minute after any check. Of two checks that start
  together, only one connects. It asks for new messages in
  the user's rooms (in muted rooms only those that mention the user), the
  user's read state, and the senders' profile names when something notifies;
  what the user chose per room or thread (a room on "all messages",
  "mentions and replies" or muted; a thread followed or kept quiet) is kept in
  the app's community preferences on this phone only, as room and thread ids
  (a thread with the time it was chosen), and is never sent to the server. The
  first request changes only with mute, as said; the other choices decide on
  the phone which of the messages notify and count as unread. The server can
  still tell that a message notified, because the names are asked for its
  sender only then, and so guess at a room on "all messages" or a followed
  thread;
  on the first check after joining, or after the switch or the permission was
  off, it also reads up to 500 of the user's own messages from the last 30
  days to learn their threads. While the app is open, with the switch on,
  notifications allowed and the room list known, the community session signs
  in with the same key as soon as the app comes to the foreground, also when
  Community is not opened, and stays connected while the app is on screen and
  for about a minute after. A message it receives then for a room that is not
  on screen notifies by the same rules and choices, once, whether the session
  or a check sees it first; the sender's profile name is asked for when the
  session does not know it yet, as by the check. A session started only for
  notifications signs in again on a later return only while these conditions
  hold; once Community or Settings uses it, it resumes on every return, as
  one they started. A phone locked with a PIN, pattern or
  password shows at most "New message in the community"; once unlocked, a
  notification shows the room, the sender and an excerpt. The worker logs no
  message, name or room. Off, Amber or not allowed: no check, no follow-up and
  no sign-in for notifications. When the relay refuses the key, to a check or
  to the session, later checks connect to nothing and the app no longer signs
  in for notifications. A session not connected then signs in again only when
  the app comes back to the screen; one started only for notifications that
  neither Community nor Settings has used since waits until one of them is
  opened. Once it is let in, notifications use the room list it already has
  (also the one from before the refusal) or else the first one it loads, then
  each later one; a session that stayed connected through a refused check
  counts again with the next list it loads.
- **Direct messages.** Community DMs (kinds 41010-41012 on the Buzz relay)
  are not end-to-end encrypted, unlike the NIP-17 messages above: they are
  NIP-29 messages in a hidden private group, so the relay and its operator
  can read them, and an attachment opens for any community member with its
  link. The relay keeps the messages, each DM's people (member list and
  kind 39000) and, per user, the DMs they hid (relay-signed kind 30622, sent
  only to that user). It also keeps the requests themselves as ordinary,
  signed events that it does not restrict on reading (Buzz source at
  d676c7b, not yet confirmed against a running relay): a hide (41012) in
  the DM, so the DM's other people can see who hid it and when, and an open
  (41010) outside any channel with one `p` tag per person, so any member may
  be able to list who opened a DM with whom. The app sends 41010 when the
  user opens a DM and when a hidden DM comes back after someone wrote in it
  (as the Buzz phone app does), so each adds such a record. DMs have no
  Leave, as in the Buzz apps. The phone keeps DMs like private rooms
  (encrypted offline cache and drafts, read state on the relay); the notification check
  asks for DM messages and for the relay's notices of DMs others opened
  with the user (kind 44100), and stores no name. Every DM screen and DM
  thread shows "Server can read".
- **Release build check.** The community integration workflow
  (`.github/workflows/community-integration.yml`) has an advisory job, `r8`,
  that builds the minified release APK (signed with the debug key, because
  the runner has no release signing configuration) and lists R8's warnings
  about missing classes. It does not block a merge, uses no secrets and
  never publishes or uploads an APK.
- Leakage of the community key from `CommunityAccounts`,
  `EncryptedCommunityKeyVault` or the export dialogs, and of an invite code
  from the join pass or an invite link, is in scope.

### Shiny Wall Account Import (0.2.5+)
- **Shiny Wall account import (read-only).** When the user connects a Shiny
  Wall account, the app signs in with the user's email and password at
  Google's Firebase servers, which run Shiny Wall's sign-in
  (`identitytoolkit.googleapis.com`; tokens are renewed at
  `securetoken.googleapis.com`). It keeps the resulting refresh and ID
  tokens, the Shiny Wall user id, the account name and its import
  bookkeeping in EncryptedSharedPreferences (`shinywall_secure_prefs`,
  excluded from backup and device transfer); the password is never stored.
  It reads only the signed-in user's own profile, activity history and own
  published routes from Shiny Wall's database on Google's servers
  (`firestore.googleapis.com`), and never writes to the account.
  Disconnecting deletes the tokens and the account name on the device; the
  import bookkeeping stays, so deleted entries and lists are not imported
  again. Deleting the Shiny Wall logbook data in Settings clears it.
  Token leakage from `ShinyWallAccountClient`/`ShinyWallTokenStore` is in
  scope.

### User Responsibility — Key Storage
The Nostr key (= the CruxCoach Account key, surfaced in *Settings → CruxCoach Account*) is a **single point of recovery** for both the account and any cloud backup encrypted with it. The app warns about this prominently on every backup-enable surface (onboarding, *what's new*, settings) and on the account screen, with a single canonical place to view + copy the key.

If a user loses their device without having stored the key elsewhere (a password manager, Amber's own backup, paper, etc.), neither their account nor their cloud backup can be restored — by them, by us, or by anyone else. This is by design: there is no centralised account that could be reset, and there is no master key that could decrypt third-party backups.

---

## Supported Versions

| Version | Supported |
|---------|-----------|
| Latest release | Yes |
| Older releases | Best effort |

We recommend always running the latest version.
