(() => {
// The Java API supplies shot coordinates and statistics. Canvas only draws them.
const $ = id => document.getElementById(id);
const season = $("season"), goalie = $("goalie"), shooter = $("shooter"), shotType = $("shotType");
let view = "scouting", seasons = [], catalog = null, activeSeason = "", requestNumber = 0;
let datasetSignature = "", statusBusy = false, catalogBusy = false;
let selectedCanvas = null;
const fmt = n => Number.isFinite(n) ? n.toLocaleString("en-US") : "—";
const dec = n => Number.isFinite(n) ? n.toFixed(1) : "—";
const pct = n => Number.isFinite(n) ? (100*n).toFixed(1)+"%" : "—";
const signed = n => Number.isFinite(n) ? (n >= 0 ? "+" : "")+n.toFixed(1) : "—";
const yearLabel = n => n+"–"+String(n+1).slice(-2);
const shotLabel = s => s === "ALL" ? "All types" : s.charAt(0)+s.slice(1).toLowerCase();

async function api(path, parameters = {}) {
  const url = path+"?"+new URLSearchParams(parameters).toString();
  const response = await fetch(url, {cache:"no-store", signal:AbortSignal.timeout(20000)});
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || "Request failed");
  return data;
}

function options(select, items, value, label, previous) {
  select.replaceChildren();
  for (const item of items) {
    const opt = document.createElement("option");
    opt.value = String(value(item));
    opt.textContent = label(item);
    select.appendChild(opt);
  }
  if ([...select.options].some(o => o.value === String(previous))) select.value=String(previous);
  select.disabled = items.length===0;
}

function updateFooter() {
  const entry=seasons.find(s => String(s.season)===season.value);
  const date=entry?new Date(entry.importedAt):null;
  $("dataImported").textContent=entry&&date&&!isNaN(date)
    ? "Imported "+date.toLocaleDateString()+" · "+fmt(entry.included)+" eligible attempts"
    : "No season imported";
}

async function checkStatus() {
  if (statusBusy) return;
  statusBusy=true;
  try {
    const status=await api("/api/status");
    $("dataState").textContent=status.state==="loading"?"Importing data…":
      status.state==="error"?"Refresh unavailable":status.seasons.length?"Data available":"No data yet";
    $("notice").textContent=status.state==="error" || status.state==="loading" || !status.seasons.length
      ? status.message : "";
    seasons=status.seasons;
    const signature=seasons.map(s=>s.season+":"+s.importedAt).join("|");
    if (signature!==datasetSignature || !activeSeason && seasons.length) {
      datasetSignature=signature;
      const old=season.value;
      options(season,seasons,s=>s.season,s=>yearLabel(s.season),old);
      updateFooter();
      if (seasons.length) await loadCatalog();
    }
    if (!seasons.length) {
      $("calculate").disabled=true;
      drawEmpty($("goalieRink"));
      drawEmpty($("shooterRink"));
      drawEmpty($("matchupGoalieRink"));
    }
  } catch (e) {
    $("dataState").textContent="Connection unavailable";
    $("notice").textContent=e.message;
  } finally {statusBusy=false;}
}

async function loadCatalog() {
  if (!season.value) return;
  const requested=season.value;
  const serial=++requestNumber;
  catalogBusy=true;
  goalie.disabled=shotType.disabled=shooter.disabled=$("calculate").disabled=true;
  try {
    const data=await api("/api/catalog",{season:requested});
    if(serial!==requestNumber || season.value!==requested)return;
    activeSeason=requested;catalog=data;
    options(goalie,catalog.goalies,p=>p.id,p=>p.name+" ("+fmt(p.attempts)+")",goalie.value);
    options(shooter,catalog.shooters,p=>p.id,p=>p.name+" ("+fmt(p.attempts)+")",shooter.value);
    options(shotType,["ALL",...catalog.types],x=>x,shotLabel,shotType.value);
    updateFooter();
  }catch(e){$("notice").textContent=e.message;}
  finally{ if(serial===requestNumber)catalogBusy=false; }
  if(serial===requestNumber)await loadView();
}

function person(select, list) {
  const entry=list.find(p=>String(p.id)===select.value);
  return entry?entry.name:"";
}
function query() {
  return {season:season.value,goalie:goalie.value,shooter:shooter.value,type:shotType.value};
}
function statRows(container,rows) {
  container.replaceChildren();
  for(const [label,value] of rows){
    const row=document.createElement("div"),name=document.createElement("dt"),number=document.createElement("dd");
    name.textContent=label;number.textContent=value;row.append(name,number);container.append(row);
  }
}
function selectView(next) {
  view=next;
  $("scouting").hidden=next!=="scouting";
  $("matchups").hidden=next!=="matchups";
  $("shooterFilter").hidden=next!=="matchups";
  $("scoutingTab").classList.toggle("active",next==="scouting");
  $("matchupsTab").classList.toggle("active",next==="matchups");
  $("scoutingTab").setAttribute("aria-selected",String(next==="scouting"));
  $("matchupsTab").setAttribute("aria-selected",String(next==="matchups"));
  loadView();
}

async function loadView() {
  if(!catalog || catalogBusy || !goalie.value || !shooter.value || !activeSeason) return;
  const serial=++requestNumber, params=query(), showing=view;
  selectedCanvas=null;
  $("calculate").disabled=true;
  if(showing==="matchups") {
    $("estimate").replaceChildren();
    $("estimateNote").textContent="Select a shot distance and angle to calculate an exploratory estimate.";
  }
  try{
    if(showing==="scouting"){
      const data=await api("/api/scouting",params);
      if(serial!==requestNumber || view!==showing)return;
      $("goalieHeading").textContent=person(goalie,catalog.goalies)+" — shot locations";
      const s=data.stats;
      $("attempts").textContent=fmt(s.attempts);
      $("onGoal").textContent=fmt(s.shotsOnGoal);
      $("xg").textContent=dec(s.expectedGoals);
      $("goals").textContent=fmt(s.goals);
      $("gsax").textContent=signed(s.gsax);
      attachRink($("goalieRink"),data.shots,$("plotCount"),$("shotDetail"));
    } else {
      const data=await api("/api/matchup",params);
      if(serial!==requestNumber || view!==showing)return;
      $("shooterHeading").textContent=person(shooter,catalog.shooters);
      $("matchupGoalieHeading").textContent=person(goalie,catalog.goalies);
      const a=data.shooter.stats,b=data.goalie.stats,h=data.headToHead;
      attachRink($("shooterRink"),data.shooter.shots,$("shooterCount"),$("matchupDetail"));
      attachRink($("matchupGoalieRink"),data.goalie.shots,$("matchupGoalieCount"),$("matchupDetail"));
      statRows($("shooterSummary"),[["Attempts",fmt(a.attempts)],["Goals",fmt(a.goals)],
        ["Expected goals",dec(a.expectedGoals)],["Goals per attempt",pct(a.goalsPerAttempt)]]);
      statRows($("matchupGoalieSummary"),[["Attempts against",fmt(b.attempts)],["Goals allowed",fmt(b.goals)],
        ["Expected goals",dec(b.expectedGoals)],["GSAx",signed(b.gsax)]]);
      statRows($("headToHead"),[["Attempts",fmt(h.attempts)],["Goals",fmt(h.goals)],["Expected goals",dec(h.expectedGoals)]]);
      $("calculate").disabled=false;
    }
  }catch(e){if(serial===requestNumber)$("notice").textContent=e.message;}
}

// A shot in the MoneyPuck attacking coordinate system is (x down ice, y across).
// We display the offensive zone: x=25..100 ft and y=-42.5..42.5 ft.
const rinkWidth=850, rinkHeight=750, p=18, scale=Math.min((rinkWidth-2*p)/85,(rinkHeight-2*p)/75);
const rinkLeft=(rinkWidth-85*scale)/2, rinkTop=(rinkHeight-75*scale)/2;
function point(x,y){return [rinkLeft+(y+42.5)*scale,rinkTop+(100-x)*scale];}
function line(ctx,x1,y1,x2,y2){const a=point(x1,y1),b=point(x2,y2);ctx.beginPath();ctx.moveTo(...a);ctx.lineTo(...b);ctx.stroke();}
function circle(ctx,x,y,r){const c=point(x,y);ctx.beginPath();ctx.arc(c[0],c[1],r*scale,0,Math.PI*2);ctx.stroke();}
function drawBase(canvas) {
  const ctx=canvas.getContext("2d");
  ctx.clearRect(0,0,rinkWidth,rinkHeight);
  ctx.fillStyle="#080808";ctx.fillRect(0,0,rinkWidth,rinkHeight);
  ctx.strokeStyle="#aaa";ctx.lineWidth=2;
  const w=85*scale,h=75*scale,r=28*scale;
  ctx.beginPath();ctx.moveTo(rinkLeft,rinkTop+h);ctx.lineTo(rinkLeft,rinkTop+r);
  ctx.quadraticCurveTo(rinkLeft,rinkTop,rinkLeft+r,rinkTop);ctx.lineTo(rinkLeft+w-r,rinkTop);
  ctx.quadraticCurveTo(rinkLeft+w,rinkTop,rinkLeft+w,rinkTop+r);ctx.lineTo(rinkLeft+w,rinkTop+h);ctx.closePath();ctx.stroke();
  ctx.save();ctx.clip();
  ctx.strokeStyle="#a65050";line(ctx,89,-42.5,89,42.5);
  ctx.strokeStyle="#888";circle(ctx,69,-22,15);circle(ctx,69,22,15);
  ctx.strokeStyle="#467fa1";ctx.lineWidth=4;line(ctx,25,-42.5,25,42.5);
  ctx.lineWidth=2;
  const net=point(89,-3),back=point(91.5,3);
  ctx.strokeStyle="#ad6860";ctx.strokeRect(net[0],back[1],6*scale,2.5*scale);
  const center=point(89,0);ctx.strokeStyle="#6e9eb5";ctx.beginPath();
  ctx.arc(center[0],center[1],6*scale,0,Math.PI);ctx.stroke();
  ctx.restore();
  return ctx;
}
function drawEmpty(canvas){drawBase(canvas);}
function drawShots(canvas,shots,selected) {
  const ctx=drawBase(canvas);
  // Draw goals last so they remain visible above dense non-goal attempts.
  for(const goal of [0,1]){
    for(const s of shots){
      if(s.goal!==goal)continue;
      const [xx,yy]=point(s.x,s.y);
      ctx.beginPath();ctx.arc(xx,yy,s.goal?3.4:2.5,0,Math.PI*2);
      ctx.fillStyle=s.goal?"rgba(229,138,93,.9)":"rgba(97,170,200,.52)";ctx.fill();
    }
  }
  if(selected){
    const [xx,yy]=point(selected.x,selected.y);
    ctx.strokeStyle="#fff";ctx.lineWidth=2;ctx.beginPath();ctx.arc(xx,yy,7,0,Math.PI*2);ctx.stroke();
  }
}
function attachRink(canvas,shots,count,detail){
  const plotted=shots.filter(s=>s.x>=25 && s.x<=100 && Math.abs(s.y)<=42.5);
  count.textContent=fmt(plotted.length)+" of "+fmt(shots.length)+" attempts plotted (offensive zone).";
  let selected=null;
  drawShots(canvas,plotted,null);
  detail.replaceChildren();
  const title=document.createElement("h2");title.textContent="Shot details";
  const note=document.createElement("p");note.className="muted";note.textContent="Click a shot on the rink.";
  detail.append(title,note);
  canvas.onclick=event=>{
    const rect=canvas.getBoundingClientRect();
    const x=(event.clientX-rect.left)*rinkWidth/rect.width,
      y=(event.clientY-rect.top)*rinkHeight/rect.height;
    let closest=null,best=12*12;
    for(const s of plotted){
      const [xx,yy]=point(s.x,s.y),d=(xx-x)**2+(yy-y)**2;
      if(d<best){best=d;closest=s;}
    }
    if(!closest)return;
    if(selectedCanvas&&selectedCanvas.canvas!==canvas)drawShots(selectedCanvas.canvas,selectedCanvas.shots,null);
    selectedCanvas={canvas,shots:plotted};
    selected=closest;drawShots(canvas,plotted,selected);describeShot(detail,selected);
  };
}
function describeShot(target,s){
  target.replaceChildren();
  const h=document.createElement("h2");h.textContent=s.goal?"Goal":"Shot (no goal)";
  const p=document.createElement("p");p.textContent=s.shooterName+" vs "+s.goalieName;target.append(h,p);
  const dl=document.createElement("dl");dl.className="stats compact";target.append(dl);
  statRows(dl,[["Team",s.team],["Shot type",shotLabel(s.type)],["Distance",dec(s.distance)+" ft"],
    ["Angle",dec(s.angle)+"°"],["MoneyPuck xG",pct(s.xg)],["Event",s.event],
    ["Period",String(s.period)],["Elapsed game time",Math.floor(s.time/60)+":"+String(s.time%60).padStart(2,"0")],
    ["Skaters",s.strength],["Rebound",s.rebound?"Yes":"No"],["Game ID",s.gameId]]);
}

$("scoutingTab").onclick=()=>selectView("scouting");
$("matchupsTab").onclick=()=>selectView("matchups");
season.onchange=loadCatalog;goalie.onchange=loadView;shooter.onchange=loadView;shotType.onchange=loadView;
$("simulate").onsubmit=async event=>{
  event.preventDefault();
  const serial=requestNumber;
  $("calculate").disabled=true;
  try{
    const result=await api("/api/simulate",{...query(),distance:$("distance").value,angle:$("angle").value});
    if(serial!==requestNumber||view!=="matchups")return;
    statRows($("estimate"),[["League xG baseline",pct(result.baselineProbability)],
      ["Adjusted estimate",pct(result.estimatedProbability)],["League comparable attempts",fmt(result.leagueAttempts)],
      ["Shooter comparable attempts",fmt(result.shooterAttempts)],["Goalie comparable attempts",fmt(result.goalieAttempts)]]);
    $("estimateNote").textContent=result.explanation;
  }catch(e){$("estimateNote").textContent=e.message;}
  finally{if(serial===requestNumber&&view==="matchups")$("calculate").disabled=false;}
};
for(const id of ["goalieRink","shooterRink","matchupGoalieRink"])drawEmpty($(id));
checkStatus();
setInterval(checkStatus,10000);

})();
