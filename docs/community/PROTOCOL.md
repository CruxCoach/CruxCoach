# Community client: protocol map

Status: spike for [#61](https://github.com/CruxCoach/CruxCoach/issues/61), 2026-11-06; phase 1 ([#73](https://github.com/CruxCoach/CruxCoach/issues/73)) in progress.

The CruxCoach community runs on a standard [Buzz](https://github.com/block/buzz) server (Apache-2.0).
This document lists what the Buzz phone app does, which events and endpoints each feature uses, how
it authenticates, and what a native client inside CruxCoach needs. It then compares the pinned
version with upstream `main` to estimate upkeep.

- **Pinned version:** `d676c7b8db30ccc15611b9ef51ed9c6f2e8a954a` (2026-10-26), image
  `ghcr.io/block/buzz:sha-d676c7b`. Everything below is read from the source at this commit.
- **Compared with:** upstream `main` at `744f3946f6fe` (2026-11-06).
- **Sources:** `NOSTR.md`, `docs/nips/NIP-*.md`, `crates/buzz-core/src/kind.rs`,
  `crates/buzz-relay/src/{router.rs,api/,handlers/}`, `crates/buzz-auth/src/`,
  `mobile/lib/` (the Flutter phone app), `deploy/compose/`.

## 1. Connection and identity

| Piece | How it works at `d676c7b` | Client needs |
|---|---|---|
| Relay | One WebSocket per community at `wss://<host>` (NIP-01). The host decides the community; there is no tenant tag on the wire. | One dedicated socket, not the app's public-relay pool. |
| Relay info | `GET /` with `Accept: application/nostr+json` (NIP-11). `self` is the relay key that signs relay-only kinds; `limitation.max_limit` is 1000. | Read `self` and drop relay-only kinds (39000–39007, 44100/44101) signed by any other key. |
| Sign-in | NIP-42. The relay sends `["AUTH", <challenge>]` right after connect. The client answers with kind 22242, tags `relay` = `wss://<host>` (no path) and `challenge`; ±60 s clock window. | Answer before any REQ. With `BUZZ_REQUIRE_AUTH_TOKEN` every read needs it. |
| Membership | NIP-43 closed community: after AUTH the relay checks `relay_members`. A non-member gets `OK false "restricted: not a relay member"`. | Treat that as "join with an invite", not as a network error; do not retry. |
| HTTP auth | NIP-98 kind 27235: exactly one `u` (full URL, normalised) and one `method` tag, `payload` = hex SHA-256 of the body on POST routes, ±60 s, each event usable once (replay set). Header `Authorization: Nostr <base64(event)>`. | Sign per request, with a random `nonce` tag as the phone app does: two equal requests in one second would otherwise be the same event, and the second one is refused. With Amber this is one approval per request unless the user allows kind 27235 permanently. |
| Rate limits | Per user: about 10 socket frames a second (50 per 5 s, every REQ, CLOSE and EVENT counts), 60 stored events a minute, 300 HTTP calls a minute. Over it: `rate-limited: quota exceeded; retry in Ns` (OK or CLOSED); also `rate-limited: too many concurrent requests`. | Send a request again after the named wait; an event only if the wait fits the sender's timeout. Batch filters (up to 10 per REQ). |
| Agents | Agent keys carry a NIP-OA `auth` tag (owner attestation) in kind 0; owners publish kind 30177 managed-agent records. Agents may authenticate through their owner (`BUZZ_ALLOW_NIP_OA_AUTH`). | Read-only: an "Agent" chip; a tap says an external AI service processes messages to it, with the owner's name if loaded. Only a verified tag counts, as in the Buzz apps (phone `nip_oa.dart` `verifiedProfileOaOwnerPubkey`, desktop `profile_valid_oa_owner_pubkey`): exactly one `auth` tag of four elements, a lowercase hex owner that is not the agent, canonical `kind=` / `created_at<` / `created_at>` conditions that hold for the kind 0, and the owner's BIP-340 signature over SHA-256(`nostr:agent-auth:` + agent + `:` + conditions). A forged or stale tag shows no chip and no owner (`OwnerAttestations`). Nothing to sign. |

## 2. Joining

| Step | Endpoint / event | Auth | Notes |
|---|---|---|---|
| Public invite (ours, not Buzz) | `GET https://<host>/join` → `302 Location: https://<host>/invite/v2.<43 base64url>`, or `503` while joining is paused | none | Our `buzz-join-invite` keeps one public invite (30 days, 50 uses, renewed hourly). The app reads it with its own HTTP client: no redirect followed, no cookies, 10 s timeouts, https only; only that exact Location counts (`PublicInvite`), every other answer is refused. The code stays in the view model's memory. An invite that ran out (`invite_exhausted`/`invite_expired`) is fetched once more, then "full right now". |
| Invite link | `https://<host>/invite/<code>`; app hand-off `buzz://join?relay=<wss://host>&code=<code>` | — | v2 codes are `v2.` + base64url of 32 bytes. Minted by owners/admins with `POST /api/invites` (`ttl_secs`, `max_uses`). A link opened from outside skips `/join`. |
| Rules | `GET /api/join-policy` → `{"policy":{terms_markdown, privacy_markdown, age_attestation_required, version}}` or `{}` | none | HTML versions at `/api/join-policy/terms` and `/privacy`. |
| Accept | `POST /api/invites/accept-policy` `{code, policy_version, age_confirmed}` → `{"receipt": …}` | none | The receipt is bound to the code and the policy version. |
| Claim | `POST /api/invites/claim` `{code, policy_receipt}` → `{"status":"joined"\|"already_member", host, role}` | NIP-98 by the joining key | Errors: `invite_expired`, `invite_exhausted`, `invite_invalid`, `join_policy_required`; 429 after 10 tries per minute. Upstream `main` adds `invite_restricted` and `invite_owner_mismatch` (an invite for someone else). A stale `policy_version` at accept-policy is `400 join_policy_not_accepted`. |
| Role | REQ `{"kinds":[13534],"limit":1}`: the relay-signed member list, `["member", <pubkey>, "owner"\|"admin"\|"member"]` per member | WS (members) | `handlers/req.rs` skips channel access for 13534-only filters; only the list the relay key signed counts. |
| Leave the community | kind 28936, content `""`, tags `[["-"]]`, `created_at` within ±120 s | WS (member) | `handlers/ingest.rs`: not stored; deletes the member row and its policy acceptances (`buzz-db` `remove_relay_member`), nothing else, so messages, profile and room memberships stay. The owner gets `invalid: relay owner cannot leave`; an admin may leave and the role ends. Then the relay closes the member's sockets with `OK false "restricted: you left this relay"`, usually before its own `OK true "info: you have left this relay"`; both mean left. A key that is no member gets `invalid: you are not a relay member`. The Buzz desktop app sends the same (`desktop/src/features/communities/leaveCommunity.ts`); the phone app can only remove a community from the device. |
| Starter rooms | The Buzz apps then create or join `#general` and `#welcome-everyone` themselves (`mobile/lib/app.dart`). | WS | **Our client does not do this**: it would put a new account into open rooms automatically. Upstream moved this to the server (see §5). |

## 3. Capabilities of the Buzz phone app

"Spike" says what the CruxCoach client does today. Kinds are Nostr event kinds; "WS" is the
authenticated WebSocket, "HTTP" a NIP-98 request.

### Rooms and forums

| Capability | Events / endpoints | Auth | What our client needs | Spike |
|---|---|---|---|---|
| My rooms | REQ kind 39002 `#p:[me]` (relay-signed member lists, `["p", key, "", role]`), then kind 39000 `#d:[ids]` | WS | Both are relay-signed; check `self`. Role tells guest (read-only) from member. | ✅ |
| Room directory | REQ kind 39000 without `#d` (relay filters by access; open rooms and mine) | WS | Paging over 1000 rooms; private and DM rooms must stay out. | ✅ |
| Room metadata | kind 39000: `d`, `name`, first `t` = type (`stream`, `forum`, `dm`, `workflow`; `system` only on request), later `t` = labels, `P` creator, `created_at`, `join_role`, `public`/`private`, `restricted`, `closed`, `hidden`, `about`, `topic`, `archived`; ephemeral rooms add `ttl` (seconds) and `ttl_deadline` (RFC 3339): the relay archives the room after that long without a new event and moves the deadline on every event (`buzz-db` `store/channel.rs`, `event_follow_up.rs`); the phone app shows "3h left" / "1d TTL" in the header (`ephemeral_channel_display.dart`). The deadline moves only in the relay's database, so a 39000 can carry an old one: our header counts from the later of `ttl_deadline` and the newest known event (top-level row or thread reply; reactions and edits carry no time here, so the chip can only show less time) plus `ttl`, and shows the TTL when that has passed or no event is known. There is no lifetime of single messages. | WS | Live 39000 updates are not fanned out; refresh on membership notices. The room header shows the time left (else the TTL) as a timer chip. | ✅ |
| Membership changes | kinds 44100 / 44101, `#p:[me]` required | WS | Live refresh of the room list. | ✅ |
| Join / leave a room | kind 9021 / 9022 with `["h", room]`, empty content | WS | Join gives the room's `join_role`; `guest` rooms are announce rooms. Leave: any member except a room's only owner (`invalid: cannot remove the last owner`); the relay then sends `member_left` (40099), new 39002 lists and a 44101 notice, so the list refreshes. The client reads "only owner" from the 39002 list (the only `owner` entry is me) and does not offer Leave there. Favourites and mute stay on the device (no Buzz sync yet); a leave clears them. | ✅ |
| Create / edit rooms | kind 9007 (`h`, `name`, `visibility`, `channel_type`), 9002 partial edit, 9008 delete | WS | Admin features, phase 2+. | — |
| Forum topics | kind 45001 with `h`; list by REQ `#h` | WS | First line as title. | ✅ |
| Forum comments | kind 45003 with `h` and `["e", parent, "", "reply"]` | WS | Comment counts per topic. | ✅ |
| Forum votes | kind 45002 | WS | Not used by the phone app at `d676c7b`. | — |

### Messages and threads

| Capability | Events / endpoints | Auth | What our client needs | Spike |
|---|---|---|---|---|
| Stream messages | kind 9 with `["h", room]` (40002 rich messages are read too; 40001 legacy) | WS | Markdown content. Own messages show at once and wait in an outbox of the client (the app process) until the timeline has them; "send again" sends the same signed event only while the relay may have it (a try of it got no answer within 15 s, or the connection dropped after it went out; a later "not sent" does not change that) and the event is at most 10 min old, since the relay refuses an event more than 900 s off its clock and checks that before duplicates (`ingest.rs`); otherwise (never sent, a refusal, older) it signs the text anew with the current time. `duplicate:` counts as taken, and the timeline showing any id the message may be stored under ends its outbox row. The × on a failed message puts its text back into the composer. Unsent texts survive the app being ended in the background (saved state of the room screen, never the signed event). Who may post: a member unless `guest`; a non-member only in an open room with `join_role` member; never in an archived room (`buzz-core` `channel.rs` `MemberRole::can_post`, relay `ingest.rs` `may_post`). | ✅ |
| Links | `buzz://channel/<uuid>` (sole path segment, no query or fragment), desktop's `buzz://channel/<uuid>/<event-id>`, `buzz://message?channel=<uuid>&id=<hex64>[&thread=<hex64>]` (only these, each once); also `buzz://join?…`, `repo`/`pr`/`issue`, `nostr-bind`, `add-community` (mobile `shared/deeplink/deep_link.dart`, desktop `messages/lib/channelLink.ts`, `buzz-cli` `links.rs`). Bare addresses are linkified by the phone app (`message_content/link_normalizer.dart`) and shown as a pill with the room's name. | — | Room and message links open in the app (thread if `thread` is set; a message elsewhere opens its room); invite, code and setup links are not followed. | ✅ room, message, thread |
| Timeline pages | NIP-CW channel window over `POST /query`: `top_level`, `include_summaries`, `include_aux`, composite cursor `until` + `before_id`; returns rows, aux, kind 39005 thread summaries and exactly one kind 39006 bounds | HTTP | Only top-level rows; exhaustion only from 39006 (`has_more`), `d` tag must echo the request cursor. Not served on WS REQ. | ✅ all pages |
| Live messages | REQ `#h:[room]`, `since` now, kinds 9/40002/40099 + aux | WS | Merge by id; replies update thread counts. | ✅ |
| Threads | NIP-10 marked tags: direct reply `["e", head, "", "reply"]`; deeper `root` + `reply`. Broadcast reply adds `["broadcast", "1"]`. Thread reads: the head by `ids` + `#h` + kinds, replies by REQ `#e:[head]`, or NIP-CW thread windows / legacy oldest-first paging over `/query` (`depth_limit`, `thread_cursor`) | WS / HTTP | Max depth 100. Unknown parents are refused. | ✅ via REQ; older pages with `until` + `before_id` |
| Thread summaries | kind 39005 (`reply_count`, `descendant_count`, `last_reply_at`, `participants`) | HTTP overlay | Only via the window query. | ✅ |
| Reactions | kind 7 with `["e", target]`; the relay derives the room from the target. No NIP-25 `p` tag of the author: the phone app, desktop and buzz-sdk (`build_reaction`) send none at `d676c7b`. Custom emoji: NIP-30 `emoji` tags, kind 30030 sets | WS | Subscribe with `#h` to get them live. Who reacted comes from the reaction events (the last `e` is the target), with or without a `p` tag; the phone app lists them on a long press (`reaction_row.dart` `showReactionDetailSheet`). | ✅ sent, taken back, who reacted (long press) |
| Edits | kind 40003 with `h` and `["e", original]`; author (or the agent's owner) only | WS | Newest edit wins, and its tags count as the message's (phone app: all; desktop and `BUZZ_MEDIA_READ_MODE=enforce`: `imeta`). So an edit repeats the message's `p`, `broadcast`, `imeta`, `mention` and `emoji` tags. The relay checks repeated `imeta` again: if the attachment no longer passes (blob gone, host renamed), it refuses the edit, and the dialog shows that. The edit dialog stays open until the relay accepts. | ✅ own messages |
| Deletes | kind 5 (own, NIP-09; the relay also lets an agent's owner delete) or kind 9005 (own, or admin). A kind 5 on a reaction takes it back | WS | Hide the target; the relay checks who may delete, so the client trusts every deletion it delivers, as the Buzz apps do. The relay soft-deletes (`events.deleted_at`, `store/event.rs` `soft_delete_event_and_update_thread`): the event stays stored, and attachments stay served (`api/media.rs` `get_blob` does not look at the message). The confirmation says so. | ✅ own messages; admins remove |
| Mentions | `["p", key]` notifies, `["mention", key]` names without notifying; at most 32 | WS | Member picker; like the Buzz apps, `p` only for room members (the relay itself does not check). A mention needs `@` at the start or after a space; the inserted name is plain words (no Markdown, no link; `.` and `_` between letters stay, so the Buzz apps still link the name). An edit keeps the message's mentions and adds none (no picker in the edit dialog); like Buzz desktop's edits it names every person as a two-field `mention` tag and marks that as the full set (`buzz:mention-snapshot`; desktop then binds names to those tags only), and the tags it repeats follow desktop's edit overlay (`applyEditTagOverlay`). | ✅ member picker |
| Pins, bookmarks, scheduled | kinds 40004, 40005, 40006, reminders 40007 / 30300 (NIP-ER, NIP-44-encrypted to self) | WS | Phase 2. | — |
| Diffs, room notices | kind 40008; kind 40099 signed by the relay key, content JSON `type` (`member_joined`, `member_left`, `member_removed`, `topic_changed`, `purpose_changed`, `channel_created`, `channel_archived`, `channel_unarchived`), `actor`, `target`, `topic`/`purpose` | WS / HTTP | Show 40099 as a one-line notice; hide unknown types; accept it only from the relay key (it is not in the relay's relay-only list, so the client checks the signer). The phone app folds runs of joins (`timeline_message.dart` `groupMembershipTimelineEntries`); at `d676c7b` it does not hide the user's own join. The client folds runs of joins into one row, hides the user's own joins, and hides joins of bots (39002 role `bot`) and agents (NIP-OA `auth` tag) except in `welcome-everyone`. | ✅ notices, diffs read |

### Media, search, DMs, canvases

| Capability | Events / endpoints | Auth | What our client needs | Spike |
|---|---|---|---|---|
| Upload | `PUT /upload`, BUD-02, body = file; images JPEG/PNG/GIF/WebP, video MP4 with H.264 (the phone app caps uploads at 100 MB), generic files (PDF, Office, ZIP, text, also APK, SVG and JS, which the type sniffer sees as ZIP, XML or unknown) as download; refused: any `audio/*`, an MP4 with only an audio track, sniffed executables (PE, ELF, Mach-O), and on the generic path every other sniffed image or video type (e.g. HEIC, TIFF, AVIF, WebM, MOV) and any non-MP4 `ftyp` container (`buzz-media/src/validation.rs`). `/media/upload` is a media-only legacy alias (images, MP4) that refuses generic files. | Blossom kind 24242 `t=upload`, `x`=sha256, `expiration` (60 s) + `X-SHA-256` header | Use `/upload`. Strip metadata, transcode HEIC/video like the phone app does. Treat every generic attachment (APK above all) as untrusted. | — |
| Media in messages | `imeta` tag (`url`, `m`, `x`, `size`, `dim`, `blurhash`, `thumb`, `duration`, `image`, `filename`) + Markdown link in content | — | Render from `imeta`. | ✅ images inline (several as a grid, viewer), video cards, voice-note rows, file chips; only blobs on the community host (slice 9) |
| Media download | `GET /media/<sha256>.<ext>` | Blossom kind 24242 `t=get`. On a server without NIP-FI enforcement (ours) verification is permissive: a token with the matching `server` tag and no `x` covers every blob on the host, `created_at` may be up to 3600 s old, and `expiration` must still be ahead (permissive mode does not cap how far) (`buzz-media/src/auth.rs`). The Buzz apps still sign per request with a 60 s expiration. | One read token per hour is enough: `expiration` about `created_at` + 3600, re-signed shortly before it is an hour old. Amber users then approve at most one signature an hour. A NIP-FI enforcing server (60 s lifetime) would need per-request tokens again. Cache in the app: since upstream `96af488d9` the server answers `Cache-Control: private, no-store` in every mode, so the HTTP cache keeps nothing. Reads check community membership only, not the room: any member with the hash can load a DM attachment (upstream's fix is `BUZZ_MEDIA_READ_MODE`, see the update below). | ✅ own OkHttp client and Coil loader per community, no redirects; one read token an hour, in memory; SHA-256 checked before showing; private rooms memory only (slice 9) |
| Voice messages | an MP4 with a 16×16 black H.264 video track (1 fps) plus the AAC audio, uploaded as `video/mp4`; `imeta` with `m video/mp4`, `filename voice-note-<name>.mp4` and `duration`; content is the plain link `[voice-note-<name>.mp4](url)`. Receivers recognise a voice note only by `m=video/mp4` plus that file name (mobile `classifyMediaUrl`, desktop `isVoiceNoteAttachment`); older events may carry `audio/*`. Waveform drawn client-side (the Buzz apps' `AndroidVoiceNotePackager`). Audio-only uploads are refused. | as upload | Recorder + MP4 envelope (MediaCodec + MediaMuxer) + player; detect incoming voice notes the same way. | ✅ playing in the app (slice 9); recording later |
| Search | NIP-50: REQ with `search`, kinds 9/40002/45001/45003, optional `#h`; one-shot, relevance order. `POST /query` adds `search_sort: "newest"` and `page`. People: `POST /profiles/search` | WS / HTTP | | — |
| Direct messages | kind 41010 command opens a DM room (relay answers `response:{channel_id}` in OK); then ordinary kind 9 in a `dm` room (readable by the relay). Hidden DMs: kind 30622. NIP-17 gift wraps (kind 1059, `#p:[me]`) are accepted too. | WS | Decide which DM model to offer (owner question). | — |
| Canvases | kind 40100 with `h`, Markdown content, newest wins, empty content removes it; the phone app loads `kinds [40100]`, `#h`, `limit 1` (`shared/relay/nostr_filters.dart`, `channel_management_provider.dart`). Any member who may post sets it (relay `ingest.rs`, `ChannelWrite::Post`). | WS | Read view: the room header opens it as a card in the safe Markdown renderer (the description when there is none). Editing: later. | ✅ read |

### People, presence, agents, huddles, notifications

| Capability | Events / endpoints | Auth | What our client needs | Spike |
|---|---|---|---|---|
| Profiles | kind 0 (`display_name`, `name`, `picture`, `about`, `nip05` only on the community domain) | WS | Batch fetch by author. Setting the name: on top of the user's own newest kind 0 (a relay may return anyone's), other fields and tags kept (an agent's `auth` tag too); the first write starts from the public profile, so the event loses nothing if it reaches public relays (it waits if no public relay answers). Later renames build on the community profile, so public changes made after the first write are not merged in; a separate key per community would end this. Two people in a room with one name get the end of their npub ("Tom · rcaj"), by the Buzz identity-naming rule v1 (`mobile/lib/shared/identity_names/`, its fixtures pass unchanged); an agent that meets a person takes its owner's name. Display only. | ✅ names, own name, short keys |
| Presence | kind 20001 (ephemeral, `online`/`away`/`offline`), owner-for-agents 20003, snapshot 40902 | WS | Optional. | — |
| Typing | kind 20002 (ephemeral) | WS | Optional. | — |
| Status | kind 30315 (NIP-38) | WS | Optional. | — |
| Unread state | NIP-RS kind 30078 `d=read-state:<slot>`, `t=read-state`, NIP-44 to self, one per installation. Marks: `<room>`, `thread:<root>`, `msg:<id>`, plus the legacy catch-up marks `activity:<room>` and `thread-activity:<root>` of older phone apps. The phone app counts top-level messages, mentions, broadcasts and replies in your threads. | WS (+ HTTP to count) | Buzz frontier-only profile (upstream `890824f07`): write only `<room>` (newest top-level message reached; a forum's topic list reads through its last comment, as the phone app does) and `thread:<root>`; read all marks; 30-day retention floor; publish own reads only, again after a reconnect or at the next start if the relay did not take them (a flag on the stored marks, not a send journal); load blobs of any age (`#t` only, checked again locally). "Mark all read" puts each room's mark at its newest unread message not dated after now (a message time, never the device clock; Buzz desktop's markAllChannelsRead marks at the latest message too). An open room counts like any other: its screen moves the mark only as far as the user scrolled, once the list has settled (rows fully on screen). A mark wanted ahead of the phone's clock is written up to now at once and completed by the client once the clock got there (at most 900 s later). A room opens only once its first unread message is loaded (up to four pages, as Buzz loads to the oldest unread item before positioning). Counting: one HTTP recount at a time, on each Ready (3 requests at once, a room alone and then with limit 200 if a joint answer fails, a room that still fails keeps its count), then live with `limit: 0`. Not yet: the mark-unread override layer (`ov_*`), extra coordinates past 40 KiB, a durable send journal for other events. NIP-44 via Amber or the local key. | ✅ |
| Agents | NIP-OA `auth` tag in kind 0, agent profiles kind 10100, personas 30175, managed agents 30177, job kinds 43001–43006, agent presence 20003 | WS | Show badges and job progress rows. | — |
| Huddles | kinds 48100–48106 (lifecycle, guidelines), reactions 24810, audio over WebSocket `/huddle/<room>/audio` | WS | Own audio stack; phase 4. | — |
| Push | NIP-PL push leases (kind 30350) registered with the relay; delivery through a push gateway that serves **APNs only**. The Android phone app has no push at `d676c7b`. | WS | UnifiedPush needs a small gateway next to the relay (phase 3). | — |

### Moderation

| Capability | Events / endpoints | Auth | What our client needs | Spike |
|---|---|---|---|---|
| Report | kind 1984 | WS | Everyone. | ✅ message or person |
| Ban / timeout | kinds 9040–9043; resolve report 9044 | WS | Admins. | — |
| Remove message / member | kind 9005 (admin delete), 9001 (remove user), 9000 (add, roles) | WS | Admins and owners. | ✅ remove message |
| Relay membership | kinds 9030–9033 (add, remove, role, workspace icon); roster kind 13534 | WS | Owners and admins. | — |
| Queues | `GET /moderation/reports`, `/moderation/audit`, `/moderation/restricted` | HTTP + moderator role | Admin screens. | — |

## 4. What the spike implements

Code: `shared/src/commonMain/kotlin/com/cruxcoach/communityclient/` (protocol, state) and
`androidApp/src/main/java/com/cruxcoach/android/communityclient/` (OkHttp transport, Quartz
signing with the local key or Amber, Compose screens).

- `CommunitySession`: one authenticated WebSocket; NIP-42 before any REQ; subscriptions survive
  reconnects; every event's signature is checked, and relay-only kinds must come from `self`.
  While `self` is unknown they are dropped (fail closed); the client fetches NIP-11 next to the
  sign-in and retries until the relay names its key. On Android the socket closes a minute after
  the app leaves the screen and reconnects when it returns.
- `CommunityApi`: NIP-11, rules, accept, claim (NIP-98), `POST /query`, NIP-CW channel windows.
- `CommunityClient`: room list (memberships + directory, live refresh), stream timeline (window +
  live), threads, forums, profiles, join, send, reply, forum post and comment. Edits, deletions and
  reactions of a thread reply tag only the reply (reactions carry no `h`; the relay derives the
  room from the target, and `#h` filters match it), so the thread view looks them up by the
  replies' ids and follows the room's aux kinds live.
- Tag shapes for every event we write match the phone app's at the pinned version.

## 5. Upstream since the pin (`d676c7b` → `main` @ `744f3946f`, 11 days)

Volume: **323 commits** in 11 days (about 29 a day; the 30 days before the pin had 294). 165 of
them touch the phone app (`mobile/lib`, +34k / −12k lines), 64 the relay crate, 20 the protocol
documents (`NOSTR.md`, `docs/nips`).

Changes that touch what the client uses:

| Change | Commit | Effect on our client |
|---|---|---|
| Unlisted open rooms: `["unlisted"]` flag on 39000, `unlisted` tag on 9002/9007, left out of directory reads for non-members | `a3a47e629` | Additive. Show a badge; nothing breaks. |
| Default rooms: `auto_join` on open stream rooms; the **relay** joins every new member into them after an invite claim; bare `["auto_join"]` on 39000 | `cde6c1bf5` | The client-side starter-room logic becomes unnecessary. A new test account would land in default rooms automatically once the server is upgraded and a room is flagged. |
| Invite revocation and claim restrictions; new errors `invite_restricted`, `invite_owner_mismatch` | `d6196a16c` | Request and response unchanged; two more error codes to map (today they show as "not valid"). |
| A second listed open room with the same name is refused | `5f8d0aab9` | Only for room creation. |
| kind 9007 must carry `h` (documented) | NOSTR.md | We already send it. |
| Compact membership discovery (kinds 39008/39009 reserved, NIP-98 query) | `66c3d6917` | Defined, not enabled. Later replaces the "my rooms via 39002" read; 39002 stays compatible. |
| WS search and REQ with a failed history read now end with `CLOSED` instead of `EOSE` | `1bb44ae9e`, `76cd4294f` | We already treat `CLOSED` as the end of a query. |
| Custom emoji entries kind 30180; read-state frontier (NIP-RS) | `5c91e0d6f`, `dafe31bfe` | Additive, phase 2. |
| Several people in one kind 9000; kind 9000 atomic | `d0dee1cb5`, `78b5dae1f` | Admin features only. |
| NIP-FI federated identity, agent tokens, NIP-AR artifact sync | several | Server/agent side; not used by the client. |

Assessment: in these 11 days nothing changed the wire format the spike uses (kinds, tags, NIP-42,
NIP-98, invite claim, NIP-CW). The changes are additive flags and server-side behaviour. The phone
app moves fast; the protocol documents move slower but steadily (20 commits). Expected upkeep:
a review of `NOSTR.md`/`docs/nips` and the relay routes before each server update, plus the CI
integration test against the new image. See the spike report for the estimate in days.

### Update 2026-12-06 (upstream `f6ed6aeec`, 805 commits after the pin)

- The server still runs the pin (NIP-11 `version` 0.2.1). Upstream released relay 0.3.0 on 2026-11-11; the
  compose template now pins it.
- The phone app left this repository (`f6ed6aeec`, now `block/buzz-mobile`); shared client rules (e.g. identity
  names) live in `block/buzz-app`. Upkeep reviews must cover all three repositories.
- Still no anonymous or non-member reads: REQ needs NIP-42, NIP-42 needs relay membership.
- Wire changes that matter for the client:
  - NIP-RS: the Buzz frontier-only retention profile (`dafe31bfe`) counts every message at or before
    now − 2592000 s (30 days) as read, unless a manual mark-unread override (`ov_*`) covers it; the override layer
    ignores the floor. Since `890824f07`, `activity:<room>` and `thread-activity:<root>`
    are legacy keys that clients must read but no longer create. The client follows the profile since slice 3
    of the port onto main (see the Unread state row), without the override layer.
  - Media read mode (`96af488d9`, `BUZZ_MEDIA_READ_MODE=off|shadow|enforce`, default off; `docs/operator-private-media.md`):
    with `enforce`, a blob is readable through any current readable reference: `imeta` `url`/`image` in a room or DM
    the reader belongs to, link-preview images, profile picture/banner, group pictures, emoji, persona avatars, the
    community icon (community-wide), and for its uploader before posting. A pasted URL in free text grants nothing,
    publishing a hash needs an upload proof or a readable reference, and only the newest live edit supplies a
    message's attachments, so edits must carry the full `imeta` set. This
    narrows the DM-attachment gap once the operator turns it on after an upgrade. `Cache-Control: private, no-store`
    applies in every mode.
  - Message pins are new commands 40010/40011 with a relay-kept list 30623; 40004 is not a pin. A pinned relay
    refuses them as unknown kinds.
  - Reactions and deletions whose `h` names another room are refused (`4bf7d8a9b`); our reactions carry no `h`.
  - Invites: list and revoke, never-expiring invites, default TTL 30 days; claim request and response unchanged.
  - Android push came with FCM only (`6b4a39882` ff.); UnifiedPush is explicitly not a conforming profile.
- Assessment unchanged: compatible for what the client uses, but about 20 commits a day.
