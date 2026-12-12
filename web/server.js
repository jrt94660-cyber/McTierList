require("dotenv").config();
const express=require("express");
const helmet=require("helmet");
const path=require("path");
const fs=require("fs");
const Database=require("better-sqlite3");

const app=express(),port=Number(process.env.PORT||3000),apiKey=process.env.API_KEY,adminToken=process.env.ADMIN_TOKEN;
if(!adminToken){console.error("Set ADMIN_TOKEN in your environment before starting.");process.exit(1);}
if(!apiKey)console.warn("API_KEY is not set; plugin assessment submissions are publicly accepted. Keep ADMIN_TOKEN private.");
const dbPath=path.resolve(process.env.DATABASE_PATH||"./data/mctierlist.sqlite");
fs.mkdirSync(path.dirname(dbPath),{recursive:true});
const db=new Database(dbPath);db.pragma("journal_mode = WAL");
db.exec(`
 CREATE TABLE IF NOT EXISTS players(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL UNIQUE COLLATE NOCASE,tier TEXT,updated_at TEXT);
 CREATE TABLE IF NOT EXISTS tests(id INTEGER PRIMARY KEY AUTOINCREMENT,player_name TEXT NOT NULL,tester_name TEXT NOT NULL,tier TEXT NOT NULL,notes TEXT NOT NULL DEFAULT '',status TEXT NOT NULL DEFAULT 'PENDING',created_at TEXT NOT NULL,reviewed_at TEXT,reviewer TEXT);
`);
function columns(table){return db.prepare("PRAGMA table_info("+table+")").all().map(c=>c.name);}
if(!columns("tests").includes("gamemode"))db.exec("ALTER TABLE tests ADD COLUMN gamemode TEXT NOT NULL DEFAULT 'crystal'");
db.exec(`
 CREATE TABLE IF NOT EXISTS player_tiers(
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  player_name TEXT NOT NULL COLLATE NOCASE,
  gamemode TEXT NOT NULL,
  tier TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(player_name,gamemode)
 );
 CREATE INDEX IF NOT EXISTS idx_tests_mode_status ON tests(gamemode,status,created_at);
`);
db.exec("INSERT OR IGNORE INTO player_tiers(player_name,gamemode,tier,updated_at) SELECT name,'crystal',tier,COALESCE(updated_at,datetime('now')) FROM players WHERE tier IS NOT NULL");
const DEFAULT_MODES={
 crystal:{displayName:"Crystal PvP",icon:"END_CRYSTAL",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 sword:{displayName:"Sword PvP",icon:"DIAMOND_SWORD",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 axe:{displayName:"Axe PvP",icon:"NETHERITE_AXE",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 mace:{displayName:"Mace PvP",icon:"MACE",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 spear:{displayName:"Spear PvP",icon:"SPEAR",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 uhc:{displayName:"UHC",icon:"GOLDEN_APPLE",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 netheritepot:{displayName:"Netherite Pot",icon:"NETHERITE_CHESTPLATE",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 smp:{displayName:"SMP",icon:"DIAMOND_PICKAXE",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]},
 bow:{displayName:"Bow PvP",icon:"BOW",tiers:["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"]}
};
app.disable("x-powered-by");app.use(helmet({contentSecurityPolicy:false}));app.use(express.json({limit:"12kb"}));
function bearer(req){const h=req.get("authorization")||"";return h.startsWith("Bearer ")?h.slice(7):"";}
function requirePlugin(req,res,next){if(apiKey && req.get("x-api-key")!==apiKey)return res.status(401).json({error:"Unauthorized plugin request"});next();}
function requireAdmin(req,res,next){if(bearer(req)!==adminToken)return res.status(401).json({error:"Unauthorized admin request"});next();}
function cleanName(v){return typeof v==="string"&&/^[A-Za-z0-9_]{3,16}$/.test(v)?v:null;}
function cleanMode(v){return typeof v==="string"&&/^[a-z0-9_-]{1,32}$/.test(v)?v.toLowerCase():"";}
function cleanTier(v){return typeof v==="string"?v.toUpperCase():"";}
function modeInfo(mode){return DEFAULT_MODES[mode]||null;}
function tierOrder(mode){return new Map((modeInfo(mode)?.tiers||[]).map((t,i)=>[t,i]));}

app.get("/api/health",(_req,res)=>res.json({status:"ok",service:"McTierList API"}));
app.get("/api/gamemodes",(_req,res)=>res.json({gamemodes:Object.entries(DEFAULT_MODES).map(([id,m])=>({id,...m}))}));
app.get("/api/leaderboard",(req,res)=>{
 const mode=cleanMode(req.query.gamemode||"crystal");if(!modeInfo(mode))return res.status(400).json({error:"Unknown gamemode"});
 const players=db.prepare("SELECT player_name AS name,tier,updated_at FROM player_tiers WHERE gamemode=?").all(mode);
 const order=tierOrder(mode);players.sort((a,b)=>(order.get(a.tier)??999)-(order.get(b.tier)??999)||a.name.localeCompare(b.name));
 res.json({gamemode:mode,tiers:modeInfo(mode).tiers,players});
});
app.get("/api/players/:name",(req,res)=>{
 const name=cleanName(req.params.name);if(!name)return res.status(400).json({error:"Invalid Minecraft username"});
 const tiers=db.prepare("SELECT gamemode,tier,updated_at FROM player_tiers WHERE player_name=? COLLATE NOCASE ORDER BY gamemode").all(name);
 if(!tiers.length)return res.status(404).json({error:"Player not found"});
 const history=db.prepare("SELECT id,tester_name,gamemode,tier,notes,status,created_at,reviewed_at FROM tests WHERE player_name=? COLLATE NOCASE AND status='APPROVED' ORDER BY reviewed_at DESC LIMIT 50").all(name);
 res.json({player:{name:tiers[0].player_name||name,tiers},history});
});
app.post("/api/tests",requirePlugin,(req,res)=>{
 const player=cleanName(req.body.player),tester=cleanName(req.body.tester),gamemode=cleanMode(req.body.gamemode||"crystal"),tier=cleanTier(req.body.tier);
 const notes=typeof req.body.notes==="string"?req.body.notes.trim().slice(0,1000):"";
 if(!player||!tester)return res.status(400).json({error:"Valid player and tester usernames are required"});
 const mode=modeInfo(gamemode);if(!mode)return res.status(400).json({error:"Unknown gamemode"});
 if(!mode.tiers.includes(tier))return res.status(400).json({error:"Invalid tier for "+gamemode,allowed:mode.tiers});
 const createdAt=new Date().toISOString();
 const result=db.prepare("INSERT INTO tests(player_name,tester_name,gamemode,tier,notes,status,created_at) VALUES(?,?,?,?,?,'PENDING',?)").run(player,tester,gamemode,tier,notes,createdAt);
 res.status(201).json({id:result.lastInsertRowid,status:"PENDING",gamemode,message:"Assessment submitted for admin review"});
});
app.get("/api/tests/pending",requireAdmin,(_req,res)=>{
 const tests=db.prepare("SELECT * FROM tests WHERE status='PENDING' ORDER BY created_at ASC").all();res.json({tests});
});
app.post("/api/tests/:id/approve",requireAdmin,(req,res)=>{
 const id=Number(req.params.id);if(!Number.isSafeInteger(id)||id<1)return res.status(400).json({error:"Invalid test ID"});
 const test=db.prepare("SELECT * FROM tests WHERE id=? AND status='PENDING'").get(id);if(!test)return res.status(404).json({error:"Pending assessment not found"});
 const mode=modeInfo(test.gamemode||"crystal");if(!mode||!mode.tiers.includes(test.tier))return res.status(400).json({error:"Assessment contains an invalid gamemode or tier"});
 const now=new Date().toISOString();
 db.transaction(()=>{
  db.prepare("UPDATE tests SET status='APPROVED',reviewed_at=?,reviewer='admin' WHERE id=?").run(now,id);
  db.prepare("INSERT INTO player_tiers(player_name,gamemode,tier,updated_at) VALUES(?,?,?,?) ON CONFLICT(player_name,gamemode) DO UPDATE SET tier=excluded.tier,updated_at=excluded.updated_at").run(test.player_name,test.gamemode||"crystal",test.tier,now);
  if((test.gamemode||"crystal")==="crystal")db.prepare("INSERT INTO players(name,tier,updated_at) VALUES(?,?,?) ON CONFLICT(name) DO UPDATE SET tier=excluded.tier,updated_at=excluded.updated_at").run(test.player_name,test.tier,now);
 })();
 res.json({success:true,player:test.player_name,gamemode:test.gamemode||"crystal",tier:test.tier});
});
app.post("/api/tests/:id/reject",requireAdmin,(req,res)=>{
 const id=Number(req.params.id);if(!Number.isSafeInteger(id)||id<1)return res.status(400).json({error:"Invalid test ID"});
 const result=db.prepare("UPDATE tests SET status='REJECTED',reviewed_at=?,reviewer='admin' WHERE id=? AND status='PENDING'").run(new Date().toISOString(),id);
 if(!result.changes)return res.status(404).json({error:"Pending assessment not found"});res.json({success:true});
});
app.use(express.static(path.join(__dirname,"public")));
app.get("*",(_req,res)=>res.sendFile(path.join(__dirname,"public","index.html")));
app.listen(port,()=>console.log("McTierList running on port "+port));
