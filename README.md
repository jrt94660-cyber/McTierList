# McTierList

A Crystal PvP tier-list platform with a web dashboard and a Paper plugin for in-game testing.

## Components
- `web/`: Node.js + Express API, SQLite storage, and a responsive web dashboard.
- `plugin/`: Paper plugin that allows authorized testers to submit player assessments from Minecraft.

## Tier scale
The default Crystal PvP ladder is **HT1, LT1, HT2, LT2, HT3, LT3, HT4, LT4, HT5, LT5** (highest to lowest). A test submission is **pending review**; it does not change a player's public tier until an admin approves it.

## Requirements
- Node.js 20+
- Java 21+ and Maven
- Paper 1.21.4+ (build against the Paper API; verify compatibility with your target server version)

## 1. Start the website/API
```bash
cd web
cp .env.example .env
npm install
npm start
```
Set unique values for `API_KEY` and `ADMIN_TOKEN` in `.env`. Open http://localhost:3000. The staff review page is at http://localhost:3000/admin.html.

For production, put the service behind HTTPS and use a persistent volume for `data/`. Do not expose the API key or admin token in browser code.

## 2. Build and install the plugin
```bash
cd plugin
mvn package
```
Copy `target/McTierList-1.0.0.jar` into the Paper server's `plugins/` directory, restart, then edit `plugins/McTierList/config.yml`.

Set the API URL to your public HTTPS website/API URL and set the same `api-key` as the website's `API_KEY`. Restart after changing config.

## 3. Give the tester rank access
The plugin checks the permission `mctierlist.test`, not a hardcoded LuckPerms group name. Give that permission to your `tester` group:
```
/lp group tester permission set mctierlist.test true
```
This keeps rank membership managed by LuckPerms.

## In-game workflow
- `/tiertest start <player>` — start a test session (tester permission required).
- `/tiertest submit <tier> [notes...]` — submit an assessment for review.
- `/tiertest cancel` — cancel your active session.
- `/tiertest reload` — reload plugin configuration (admin permission).

Tier values: `HT1 LT1 HT2 LT2 HT3 LT3 HT4 LT4 HT5 LT5`.

## API
- `GET /api/health`
- `GET /api/leaderboard`
- `GET /api/players/:name`
- `GET /api/tests/pending` — requires `Authorization: Bearer ADMIN_TOKEN`
- `POST /api/tests` — requires `X-API-Key: API_KEY`; creates a pending assessment
- `POST /api/tests/:id/approve` — requires admin token; applies the submitted tier
- `POST /api/tests/:id/reject` — requires admin token

The plugin authenticates using the API key. The admin endpoints are intended for trusted administrators only.

## Notes
- This is an initial working MVP. It deliberately does not claim a universal Crystal PvP testing protocol; define match rules and evidence requirements with your tier-list staff.
- Use a reverse proxy with HTTPS in production. Restrict access to the admin token and API key.
- Back up `web/data/mctierlist.sqlite` regularly.
