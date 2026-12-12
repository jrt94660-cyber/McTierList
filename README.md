# McTierList

A multi-gamemode PvP tier-list platform with a web dashboard and a Paper plugin for in-game testing.

## Components
- web/: Node.js + Express API, SQLite storage, public leaderboards, player lookup, and admin review.
- plugin/: Paper plugin with independent FIFO testing queues and active sessions per gamemode.

## Gamemodes and tiers
Default modes: Crystal PvP, Sword PvP, Axe PvP, Mace PvP, Spear PvP, UHC, Netherite Pot, SMP, and Bow PvP. Each has its own material icon identifier and independent tier ladder. The default ladder is HT1, LT1, HT2, LT2, HT3, LT3, HT4, LT4, HT5, LT5 (highest to lowest).

Gamemodes are configured in plugin/src/main/resources/config.yml. The website currently exposes the same default mode catalog in web/server.js; add a matching entry there when adding a new mode. A player's result in one mode never overwrites another mode's tier.

## Requirements
- Node.js 20+
- Java 21+ and Maven (the Paper 26.3 server itself requires Java 25)
- Paper 1.21.4 through 26.3 (forward compatibility should be verified on each target build)

## Website/API
Run: cd web, copy .env.example to .env, npm install, npm start. Set API_KEY and ADMIN_TOKEN in .env. The staff review page is /admin.html. Use HTTPS and persistent storage in production.

Database startup automatically migrates existing single-tier player records into the Crystal PvP tier table. Back up the SQLite database before upgrading.

## Plugin
Version: 1.3.0. The plugin keeps `api-version: '1.21'` and Java 21 bytecode so it can retain compatibility with 1.21.x while targeting newer Paper servers through 26.3; Paper 26.3 servers must run on Java 25. Spear PvP is available as the `spear` gamemode with the `SPEAR` icon.

Run mvn package from plugin/. Install the generated JAR, restart Paper, then configure plugins/McTierList/config.yml with the website URL. The API key is optional: leave it blank if the website is running without API_KEY, or enter the matching key if the website has API_KEY configured. Leave api.base-url blank to run the in-game queues without online website syncing; submitted results will not reach the website in that mode.

### PlaceholderAPI
PlaceholderAPI is optional (soft dependency). If installed, McTierList registers the `mctierlist` expansion and refreshes online players' approved tiers from the website API into a short-lived cache.

Placeholders (append a gamemode key such as `crystal`, `sword`, `axe`, `mace`, `spear`, `uhc`, `netheritepot`, `smp`, or `bow` to query that mode):
- `%mctierlist_tier%` / `%mctierlist_tier_crystal%` — tier (defaults to Crystal PvP).
- `%mctierlist_tier_formatted%` / `%mctierlist_tier_formatted_spear%` — tier with a blue legacy color code.
- `%mctierlist_tier_item%` / `%mctierlist_tier_item_spear%` — Bukkit material name for the mode's item icon (for example, `SPEAR`).
- `%mctierlist_gamemode%` / `%mctierlist_gamemode_spear%` — gamemode display name.
- `%mctierlist_has_tier%` / `%mctierlist_has_tier_spear%` — `true` or `false`.

These placeholders expose text/material identifiers; PlaceholderAPI text alone cannot render an actual item texture in a normal text scoreboard. The website leaderboard renders the corresponding Minecraft item texture beside each tier.

Give the LuckPerms tester group access: /lp group tester permission set mctierlist.test true

## In-game workflow
- /tiertest request [gamemode] — join that mode's FIFO queue; defaults to crystal.
- /tiertest queue [gamemode] — view that mode's active test and waiting list.
- /tiertest next <gamemode> — start the next online player in that mode's queue.
- /tiertest submit <player> <tier> [notes...] — submit a result for the active player; the name must match the player currently being tested. — submit the active test for admin review.
- /tiertest cancel — cancel your active test.
- /tiertest reload — reload configuration (gamemode additions/removals require a restart).

Each mode has its own active test, so testers can work in different modes at the same time. Queue state is in memory and resets on server restart.

## API
- GET /api/health
- GET /api/gamemodes
- GET /api/leaderboard?gamemode=crystal
- GET /api/players/:name — all ranked modes and approved history
- GET /api/tests/pending — admin bearer token required
- POST /api/tests — API key required only when the server is configured with API_KEY; body includes player, tester, gamemode, tier, and optional notes
- POST /api/tests/:id/approve and /reject — admin bearer token required

Assessment submissions remain pending until approved. Only approved tests update the public leaderboard.
