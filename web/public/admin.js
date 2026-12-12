const tokenInput=document.querySelector("#token"),queue=document.querySelector("#queue"),status=document.querySelector("#status");
function authHeaders(){return {"Authorization":"Bearer "+tokenInput.value.trim(),"Content-Type":"application/json"};}
async function loadQueue(){
  if(!tokenInput.value.trim()){status.textContent="Enter your admin token.";return;}
  status.textContent="Loading pending assessments…";queue.textContent="";
  try{
    const response=await fetch("/api/tests/pending",{headers:authHeaders()});const data=await response.json();
    if(!response.ok)throw new Error(data.error||"Unable to load queue");
    if(!data.tests.length){queue.textContent="No pending assessments.";status.textContent="Queue is clear.";return;}
    for(const test of data.tests){
      const card=document.createElement("div");card.className="tier-row";
      const tier=document.createElement("div");tier.className="tier-label";tier.textContent=test.tier;
      const body=document.createElement("div");body.className="tier-players";body.style.display="block";
      const title=document.createElement("strong");title.textContent=test.player_name+" · "+test.tier;
      const detail=document.createElement("p");detail.className="empty";detail.textContent="Tester: "+test.tester_name+" · "+new Date(test.created_at).toLocaleString();
      const notes=document.createElement("p");notes.textContent=test.notes||"No notes supplied.";
      const approve=document.createElement("button");approve.textContent="Approve";approve.className="refresh";approve.style.marginRight="8px";
      const reject=document.createElement("button");reject.textContent="Reject";reject.className="refresh";
      approve.addEventListener("click",()=>review(test.id,"approve",card));reject.addEventListener("click",()=>review(test.id,"reject",card));
      body.append(title,detail,notes,approve,reject);card.append(tier,body);queue.append(card);
    }
    status.textContent=data.tests.length+" pending assessment(s).";
  }catch(error){status.textContent=error.message;queue.textContent="Could not load the review queue.";}
}
async function review(id,action,card){
  try{const response=await fetch("/api/tests/"+id+"/"+action,{method:"POST",headers:authHeaders(),body:"{}"});const data=await response.json();if(!response.ok)throw new Error(data.error||"Review failed");card.remove();status.textContent="Assessment "+(action==="approve"?"approved.":"rejected.");if(!queue.children.length)queue.textContent="No pending assessments.";}
  catch(error){status.textContent=error.message;}
}
document.querySelector("#load").addEventListener("click",loadQueue);
tokenInput.addEventListener("keydown",e=>{if(e.key==="Enter")loadQueue();});
