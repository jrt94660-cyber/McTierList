require("dotenv").config();
const express = require("express");
const helmet = require("helmet");
const path = require("path");
const fs = require("fs");
const Database = require("better-sqlite3");

const app = express();
const port = Number(process.env.PORT || 3000);
const apiKey = process.env.API_KEY;
const adminToken = process.env.ADMIN_TOKEN;
if (!apiKey || !adminToken) {
  console.error("Set API_KEY and ADMIN_TOKEN in your environment before starting.");
  process.exit(1);
}

const dbPath = path.resolve(process.env.DATABASE_PATH || "./data/mctierlist.sqlite");
fs.mkdirSync(path.dirname(dbPath), { recursive: true });
const db = new Database(dbPath);
db.pragma("journal_mode = WAL");
db.exec(`
  CREATE TABLE IF NOT EXISTS players (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL UNIQUE COLLATE NOCASE,
    tier TEXT,
    updated_at TEXT
  );
  CREATE TABLE IF NOT EXISTS tests (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    player_name TEXT NOT NULL,
    tester_name TEXT NOT NULL,
    tier TEXT NOT NULL,
    notes TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'PENDING',
    created_at TEXT NOT NULL,
    reviewed_at TEXT,
    reviewer TEXT
  );
`);

const TIERS = ["HT1", "LT1", "HT2", "LT2", "HT3", "LT3", "HT4", "LT4", "HT5", "LT5"];
const tierRank = new Map(TIERS.map((tier, index) => [tier, index]));
app.disable("x-powered-by");
app.use(helmet({ contentSecurityPolicy: false }));
app.use(express.json({ limit: "12kb" }));

function bearer(req) {
  const header = req.get("authorization") || "";
  return header.startsWith("Bearer ") ? header.slice(7) : "";
}
function requirePlugin(req, res, next) {
  if (req.get("x-api-key") !== apiKey) return res.status(401).json({ error: "Unauthorized plugin request" });
  next();
}
function requireAdmin(req, res, next) {
  if (bearer(req) !== adminToken) return res.status(401).json({ error: "Unauthorized admin request" });
  next();
}
function cleanName(value) {
  return typeof value === "string" && /^[A-Za-z0-9_]{3,16}$/.test(value) ? value : null;
}
function cleanTier(value) {
  return typeof value === "string" ? value.toUpperCase() : "";
}

app.get("/api/health", (_req, res) => res.json({ status: "ok", service: "McTierList API" }));
app.get("/api/leaderboard", (_req, res) => {
  const players = db.prepare("SELECT name, tier, updated_at FROM players WHERE tier IS NOT NULL").all();
  players.sort((a, b) => tierRank.get(a.tier) - tierRank.get(b.tier) || a.name.localeCompare(b.name));
  res.json({ tiers: TIERS, players });
});
app.get("/api/players/:name", (req, res) => {
  const name = cleanName(req.params.name);
  if (!name) return res.status(400).json({ error: "Invalid Minecraft username" });
  const player = db.prepare("SELECT name, tier, updated_at FROM players WHERE name = ?").get(name);
  if (!player) return res.status(404).json({ error: "Player not found" });
  const history = db.prepare("SELECT id, tester_name, tier, notes, status, created_at, reviewed_at FROM tests WHERE player_name = ? COLLATE NOCASE AND status = 'APPROVED' ORDER BY reviewed_at DESC LIMIT 25").all(name);
  res.json({ player, history });
});

app.post("/api/tests", requirePlugin, (req, res) => {
  const player = cleanName(req.body.player);
  const tester = cleanName(req.body.tester);
  const tier = cleanTier(req.body.tier);
  const notes = typeof req.body.notes === "string" ? req.body.notes.trim().slice(0, 1000) : "";
  if (!player || !tester) return res.status(400).json({ error: "Valid player and tester usernames are required" });
  if (!tierRank.has(tier)) return res.status(400).json({ error: "Invalid tier", allowed: TIERS });
  const createdAt = new Date().toISOString();
  const result = db.prepare("INSERT INTO tests (player_name, tester_name, tier, notes, status, created_at) VALUES (?, ?, ?, ?, 'PENDING', ?)").run(player, tester, tier, notes, createdAt);
  res.status(201).json({ id: result.lastInsertRowid, status: "PENDING", message: "Assessment submitted for admin review" });
});

app.get("/api/tests/pending", requireAdmin, (_req, res) => {
  const tests = db.prepare("SELECT * FROM tests WHERE status = 'PENDING' ORDER BY created_at ASC").all();
  res.json({ tests });
});
app.post("/api/tests/:id/approve", requireAdmin, (req, res) => {
  const id = Number(req.params.id);
  if (!Number.isSafeInteger(id) || id < 1) return res.status(400).json({ error: "Invalid test ID" });
  const test = db.prepare("SELECT * FROM tests WHERE id = ? AND status = 'PENDING'").get(id);
  if (!test) return res.status(404).json({ error: "Pending assessment not found" });
  const now = new Date().toISOString();
  const approve = db.transaction(() => {
    db.prepare("UPDATE tests SET status = 'APPROVED', reviewed_at = ?, reviewer = 'admin' WHERE id = ?").run(now, id);
    db.prepare("INSERT INTO players (name, tier, updated_at) VALUES (?, ?, ?) ON CONFLICT(name) DO UPDATE SET tier = excluded.tier, updated_at = excluded.updated_at").run(test.player_name, test.tier, now);
  });
  approve();
  res.json({ success: true, player: test.player_name, tier: test.tier });
});
app.post("/api/tests/:id/reject", requireAdmin, (req, res) => {
  const id = Number(req.params.id);
  if (!Number.isSafeInteger(id) || id < 1) return res.status(400).json({ error: "Invalid test ID" });
  const result = db.prepare("UPDATE tests SET status = 'REJECTED', reviewed_at = ?, reviewer = 'admin' WHERE id = ? AND status = 'PENDING'").run(new Date().toISOString(), id);
  if (!result.changes) return res.status(404).json({ error: "Pending assessment not found" });
  res.json({ success: true });
});

app.use(express.static(path.join(__dirname, "public")));
app.get("*", (_req, res) => res.sendFile(path.join(__dirname, "public", "index.html")));
app.listen(port, () => console.log(`McTierList running on port ${port}`));
