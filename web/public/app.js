const tiers=["HT1","LT1","HT2","LT2","HT3","LT3","HT4","LT4","HT5","LT5"];
const board=document.querySelector("#leaderboard");
async function load(){
  board.innerHTML='<p class="loading">Loading rankings…</p>';
  try{
    const response=await fetch("/api/leaderboard");
    if(!response.ok)throw new Error("Could not load leaderboard");
    const data=await response.json();
    board.innerHTML="";
    for(const tier of tiers){
      const row=document.createElement("div");row.className="tier-row";
      const label=document.createElement("div");label.className="tier-label";label.textContent=tier;
      const names=document.createElement("div");names.className="tier-players";
      const players=data.players.filter(p=>p.tier===tier);
      if(!players.length){const empty=document.createElement("span");empty.className="empty";empty.textContent="No ranked players";names.append(empty);}
      for(const player of players){const chip=document.createElement("span");chip.className="player";chip.textContent=player.name;names.append(chip);}
      row.append(label,names);board.append(row);
    }
  }catch(error){board.textContent=error.message;}
}
document.querySelector("#refresh").addEventListener("click",load);
document.querySelector("#searchBtn").addEventListener("click",searchPlayer);
document.querySelector("#search").addEventListener("keydown",e=>{if(e.key==="Enter")searchPlayer();});
async function searchPlayer(){
  const name=document.querySelector("#search").value.trim();
  const output=document.querySelector("#searchResult");
  if(!/^[A-Za-z0-9_]{3,16}$/.test(name)){output.textContent="Enter a valid Minecraft username.";return;}
  output.textContent="Searching…";
  try{
    const response=await fetch("/api/players/"+encodeURIComponent(name));
    const data=await response.json();
    if(!response.ok)throw new Error(data.error||"Player not found");
    output.textContent=data.player.name+" — "+(data.player.tier||"Not ranked")+" · "+data.history.length+" approved test record(s)";
  }catch(error){output.textContent=error.message;}
}
load();
