# GTLTagger tracking (automatic statistics about your own fights)

Tracking records statistics about **your own** competitive activity and uploads them to the GlobalTierlist API so they
can later power profiles, leaderboards and bot commands. It is a **statistics** system: it never awards, changes,
promotes or demotes an official GlobalTierlist tier. It is **on by default on a fresh installation**. A first-launch notice explains the feature, and you can turn it off at any time.

```
/gtltagger tracking            status (same as /gtltagger tracking status)
/gtltagger tracking info       exactly what is collected / stored / sent
/gtltagger tracking on         enable tracking again
/gtltagger tracking off        stop recording and uploading
/gtltagger tracking clear      delete the not-yet-uploaded events from this computer
/gtltagger tracking export     write the pending events to config/gtltagger-tracking-export.json to inspect them
/gtltagger tracking delete     opt out AND ask the server to delete everything this account uploaded
```

## What is collected, stored and sent

Only events **you take part in**. Fights, kills or deaths between two other players are ignored.

| Event | Contents |
|---|---|
| `kill` / `death` | time, your UUID+name, your opponent's UUID+name (if known), detected gamemode (or none), each player's GTL tier at that moment, confidence, source |
| `fight_started` / `fight_ended` | the above for every participant (up to 8), start/end, winner/loser only if reliable, whether the fight was fully or only partly observed |
| `encounter` | an opponent who actually fought you (first time per 30 min) |
| `session_started` / `session_ended` | start/end of a connection the mod observed (observed time, **not** total playtime) |

**Never collected:** chat, passwords, files, coordinates, the server address, hardware/system information, or anything
about players who did not fight you. Players merely standing nearby are used only in memory to judge whether a fight's
start was observed and are never queued or uploaded.

* **Stored locally:** `config/gtltagger-tracking-queue.jsonl` (pending events), `config/gtltagger-tracking-session.json`
  (crash recovery marker). Events are removed only after the server acknowledged them.
* **Sent:** to `https://globaltierlist-api.vercel.app/api/tracking/*` (override: `trackingApiUrl` in the config), in
  batches, in the background, with timeouts and exponential back-off (5 s doubling to 15 min).
* **Identity:** no Mojang, Discord, website or manual player verification is required. The mod uses the UUID and
  username assigned to your local player by the connected Minecraft server. This supports premium and offline/cracked
  servers. Offline UUIDs are server/name-derived and are not proof of account ownership; a server or proxy may also
  assign forwarded UUIDs.
* **Opponents did not opt in:** they appear only as UUID, name and tier snapshot inside **your** events. The server
  builds statistics only for players who opted in and uploaded, so no statistics profile exists for an opponent.
* Turning tracking off stops recording immediately and stops uploading the queue (it stays on disk until you `clear` it).
  `delete` also removes your uploaded events, sessions, fight links and statistics server-side.

## How reliable is it? (confidence)

Tiertagger is a **client-side** mod. Every event has a confidence:

* **DETECTED** - directly observed by this client with supporting evidence, e.g. the server's structured death
  message names you as the killer or victim, or your own death state.
* **INFERRED** - estimated from incomplete signals: a hit attributed because you swung, the opponent became hurt and
  was in reach; a killer guessed from the last player who hit you.
* **VERIFIED** - reserved for a future trusted server-side source. **The mod never produces it, and the API rejects it.**

A victim who merely disappears produces **no** kill. A fight whose start or end was not both observed is marked
`partial` and carries no duration and no winner; a winner is only set for a 1v1 fight that ended with a death where
the killer was named by a DETECTED signal.

### Known limitations (honest list)

* **No packet-level attribution.** Damage/kill attribution uses per-tick heuristics (hurt flash + swing + distance), so
  those events are INFERRED. If several players could have hit you, **nothing** is attributed. Hooking the damage
  packet would be more precise but needs per-version packet mixins I could not compile-test.
* **Death messages are only used when the server sends vanilla-style translatable death messages** (`death.*`).
  Servers with custom formatting, instant-respawn/arena plugins, hidden health/damage or vanish will produce fewer or
  only INFERRED events. Both players must be in render distance.
* Gamemode comes from the existing kit detector; if it detects nothing the event has `gamemode: null` (never guessed).
* A crash leaves a session without an end; it is closed on next launch as `unknown` with **no duration claimed**.
* Offline/cracked UUIDs are usually name-derived and may change if the username or server authentication/forwarding
  configuration changes. The mod tracks the UUID supplied by the server it is currently connected to.
* If the API has no event with a given tier it is stored as `unavailable` / `unknown` / `untested` / `unranked`, never invented.
* Opponent tiers are the **client's** view at event time (its cached official tier data). The API additionally records
  official tier snapshots server-side (see `TRACKING_API.md`).
* Tracking controls are chat commands; there is no settings-screen toggle; tracking is enabled by default on a fresh install.

## Status of this implementation

| Area | Status |
|---|---|
| Event model, combat/fight state machine, sessions, tier snapshots on events | implemented, unit-tested (javac + stubs) |
| Persistent queue, batching, back-off, restart recovery, default-on policy and opt-out gating | implemented, unit-tested |
| Upload flow vs. a scripted fake server | tested (outage, 401, 403, 413, 400, 429, 5xx, duplicates, partial acks) |
| Mod events -> real API validation/ingest code | tested (events generated by the Java tests are ingested by the Node code) |
| Minecraft glue (`client/tracking/TrackingGlue.java`: tick snapshots, death messages, disconnect, automatic token issue, commands) | **written, NOT compiled or run** - needs Minecraft jars (see below) |

### Minecraft-version glue - please check the build
`com/gtltagger/client/tracking/TrackingGlue.java` is the only version-specific tracking file. It uses Fabric API events
plus plain entity getters and **has not been compiled or run** (no Minecraft jars were available while writing it).
It exists in two flavours: Yarn names (root and `jar2-1.21.9-1.21.11`) and Mojang names (`jar3`..`jar5`, 26.x).
The uploader uses the active local-player UUID/name, not a Mojang session challenge. The Yarn flavour assumes `MinecraftClient#getSession()/getSessionService()`; the 1.21.9+ variant is the most
likely to need a small fix. **If a variant fails to compile because of this file, delete it together with the two lines
in `GTLTaggerClient` that mention `TrackingGlue`; nothing else depends on it.** Run your GitHub Actions build and tell
me the first error.

Manual in-game checks (one premium player and one offline/cracked player on supported servers with vanilla death messages): opt in, fight, `/gtltagger
tracking status` shows events accepted by the server; kill/death/fight appear in MongoDB with the expected confidence.
