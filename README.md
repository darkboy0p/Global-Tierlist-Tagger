# GTL Tiertagger

**See Global Tierlist (GTL) tiers. Everywhere.**

GTL Tiertagger is a client-side Fabric mod for the
[**Global Tierlist**](https://gtltierlist.vercel.app), pulling live player
tier data straight into your game and showing it right where you're already
looking — the TAB list, nametags above players' heads, and your own
on-screen HUD. No more alt-tabbing to the tier list website mid-fight.

🌐 **Global Tierlist website:** [gtltierlist.vercel.app](https://gtltierlist.vercel.app)

## ✨ Features

- 🏷️ **TAB list tiers** — every GTL-tested player in the TAB list gets
  their tier shown next to their name, with a real icon for the kit it was
  tested in (NethPot, Pot, Crystal, Sword, UHC, Axe, SMP, Mace).
- 🎮 **In-world nametags** — the same tier + icon can also show on a
  player's nametag above their head, so you know who you're fighting before
  you're even close enough to check TAB.
- 📊 **On-screen HUD** — a movable, resizable HUD showing your Global
  Tierlist tier info at a glance, positioned however you like via
  `/gtltagger settings` or the HUD position screen.
- 🧩 **Every gamemode** — all kits the Global Tierlist API returns are
  supported, not just a fixed list. Gamemodes added to the tier list later
  show up automatically (TAB, nametags, HUD, search, settings cyclers and
  kit detection); the eight classic kits keep their custom icons, new ones
  show tier text without an icon.
- 🔍 **Player search** — look up any player's tiers (and peaks) across every
  gamemode without leaving the game: live name suggestions with
  autocomplete (↑/↓ to pick, Tab to complete, Enter to search), results that
  update as you type, and a scrollable list for players with many modes.
- 🤖 **Automatic kit detection** — reads your server's scoreboard title and
  TAB header/footer to figure out which kit you're playing, using a large
  keyword list per gamemode (e.g. NethPot also matches "neth pot",
  "netherite pot", "npot", "nethop" …; Pot matches "diapot", "diamond pot";
  Crystal matches "cpvp", "crystal pvp"; plus Bow, Vanilla, Sumo, Cart and
  other modes the tier list adds). Longest keyword wins, spelling/colour
  codes/punctuation don't matter, and it never matches inside other words.
  `/gtltagger detect` tells you what it currently sees.
- 🏷️ **Tags that actually show up** — if a player isn't ranked in your chosen
  kit, the mod now falls back to their *best* tier in any kit instead of
  hiding the tag. Players who are on the list but have no tier ("verified"
  only) show as **Unranked**. Works with Bedrock names (`.Name`), nicked
  names, and servers whose TAB list uses custom display names
  (`[VIP] Name`). Each of these has a toggle in settings.
- 💎 **Booster badge & 🛡️ Tester badge** — a pink gem after the name of server
  boosters and a blue shield after certified testers, in the TAB list, over
  heads, on the HUD and in player search. Boosters come from `/api/boosters`
  (plus the `is_booster` flag on `/api/players`), testers from `/api/testers`
  — separate endpoints, refreshed every 10 minutes, cached in
  `config/gtltagger-roster.json`. Each badge has its own toggle and a
  "Badges" setting for where it shows (Tab / Tag / both / off).
- 🔤 **Custom tag font** — tier text uses the bundled **Outfit Bold** font
  (turn it off with "Custom Font" in settings). Size/shift can be tuned in
  `assets/gtltagger/font/text.json`. Outfit is © The Outfit Project Authors,
  SIL Open Font License 1.1 (see `font/Outfit-OFL.txt`).
- 🧩 **Server-style kit names** — `modern_nethpot`, `modern_neth`,
  `modern_pot`, `classic_crystal`, `legacy_sword` … (prefixes modern /
  classic / legacy / new / old / ranked) are detected too.
- 📈 **Tracking (opt-in, off by default)** — statistics about your own fights (kills, deaths, fights, opponents,
  per-gamemode and per-tier results) uploaded to GlobalTierlist for premium and offline/cracked players using server-provided UUIDs; no player-side account verification is required.
  Never changes official tiers. See [TRACKING.md](TRACKING.md) for exactly what is collected, its limits and the
  `/gtltagger tracking ...` commands.
- 💾 **Offline cache** — the last tier download is saved to
  `config/gtltagger-cache.json`, so tags appear instantly on launch and keep
  working if the API is down. `/gtltagger status` shows data age and size.
- 🎯 **Independent Left/Right slots** — track two different kits at once
  (e.g. your current kit on the left, always-visible Crystal on the right),
  each with its own TAB / Nametag / Both / Off toggle.
## ⌨️ Default keybinds

| Key | Action |
|---|---|
| `G` | Cycle the Left slot's gamemode |
| `K` | Cycle the Right slot's gamemode |
| `H` | Open player search |

All keybinds are rebindable in-game, either from GTL Tiertagger's own
Settings screen or from vanilla's Controls & Keybinds menu under "GTLTagger".
An extra "Open Settings" keybind exists too but ships unbound — set it
yourself if you want it.

## 💬 Commands

- `/gtltagger` or `/gtltagger settings` — open the settings menu
- `/gtltagger status` — how many players are loaded and how fresh the data is
- `/gtltagger detect` — which kit the mod currently detects on this server
- `/gtltagger tracking [status|info|on|off|clear|export|delete]` — opt-in fight tracking (see TRACKING.md)
- `/gtltagger reload` — force-refresh tier data from Global Tierlist

## 🧩 Which jar do I need?

Minecraft changed its client APIs too much for one jar, so there is one jar
per range (5 in total). GitHub Actions builds all of them:

| Minecraft | Java | Jar (Actions artifact) | Source folder |
|---|---|---|---|
| 1.21.1 – 1.21.8 | 21 | `GTLTagger` | repo root |
| 1.21.9 – 1.21.11 | 21 | `GTLTagger-1.21.9-1.21.11` | `jar2-1.21.9-1.21.11/` |
| 26.1.x | 25 | `GTLTagger-26.1.x` | `jar3-26.1/` |
| 26.2 | 25 | `GTLTagger-26.2` | `jar4-26.2/` |
| 26.3 | 25 | `GTLTagger-26.3` | `jar5-26.3/` |

Minecraft 26.x changes its client API in every minor release, so a new
26.x release needs its own folder (copy the newest one and edit
`src/main/java/com/gtltagger/client/compat/Mc.java`).

**Status:** the root jar and the 1.21.9–1.21.11 jar are adapted from code that
has built before; the 26.x projects are first drafts written from the published
porting notes and have not been compiled yet - expect a first-run fix or two
(usually in `client/compat/Mc.java`).

## 📦 Requirements

- Minecraft **1.21.1 – 1.21.8**
- [Fabric Loader](https://fabricmc.net/use/) 0.16.14+
- [Fabric API](https://modrinth.com/mod/fabric-api) (matching your MC
  version)
- Java 21

GTL Tiertagger is **client-side only** — no server installation needed.

## 🛠️ Building from source

One jar covers every supported Minecraft 1.21.x version (1.21.1 – 1.21.8).
GitHub Actions compiles it against 1.21.1 and then compile-checks the same
source against 1.21.2 – 1.21.8:

1. Push to GitHub and open the **Actions** tab.
2. Download the **GTLTagger** artifact from the finished **Build** run.
3. Pushing a tag like `v1.1.0` also publishes the jar as a GitHub Release.

Local build (JDK 21): `gradle build` (jar in `build/libs/`; local builds
compile against whatever `gradle.properties` says - the CI jar uses 1.21.1).

## 🔒 Privacy

GTLTagger has **no telemetry**. It only downloads the public Global Tierlist data and stores its settings locally.

## 🙌 Credits

Created by **[@darkboyop](https://github.com/darkboyop)** for the
[Global Tierlist](https://gtltierlist.vercel.app).

The search screen's behaviour (name suggestions, live results) is inspired by
[uku3lig/TierTagger](https://github.com/uku3lig/TierTagger) (MPL-2.0); the
implementation in this repo is separate, and no TierTagger source code is
included.

### AI assistance disclosure

Parts of this project's code were written with the help of an AI assistant
(Anthropic's Claude) and reviewed/maintained by the author. This project is
not published on Modrinth.

## 💬 Support / Community

Questions, bug reports, or feature requests — join the Discord:
**[discord.gg/6Yvgvr8Vdy](https://discord.gg/6Yvgvr8Vdy)**

Or check out the Global Tierlist itself: **[gtltierlist.vercel.app](https://gtltierlist.vercel.app)**

## 📄 License

All Rights Reserved — see [LICENSE](LICENSE). Compiled builds (the jar on
Modrinth/GitHub) are free to download and use; the source code is not
licensed for reuse or redistribution without permission.
