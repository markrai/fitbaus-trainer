'use strict';

const byId=id=>document.getElementById(id);
const el=(tag,text,cls)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;};
const add=(parent,tag,text,cls)=>{const n=el(tag,text,cls);parent.append(n);return n;};
const num=v=>Number.isFinite(v)?new Intl.NumberFormat('en-US',{maximumFractionDigits:1}).format(v):'—';
const mins=v=>num(v/60);
const list=v=>Array.isArray(v)?v:[];
const svgNS='http://www.w3.org/2000/svg';
const svg=(tag,attrs={},text)=>{const n=document.createElementNS(svgNS,tag);for(const [k,v] of Object.entries(attrs))n.setAttribute(k,String(v));if(text!=null)n.textContent=text;return n;};
let generation=0,timer=null,controller=null,lastSnapshot=null,lastChartKey='',lastLearningKey='',selectedBands=new Map(),detailsState=new Map();

function panel(parent,title,wide=false){
  const n=add(parent,'section',null,'panel'+(wide?' wide':''));
  add(n,'h2',title);return n;
}
function message(parent,text){add(parent,'p',text,'muted');}
function detailTable(parent,key,headers,rows,label='Show values'){
  const d=add(parent,'details');d.open=detailsState.get(key)||false;
  d.addEventListener('toggle',()=>detailsState.set(key,d.open));
  add(d,'summary',label);
  const wrap=add(d,'div',null,'table-wrap'),table=add(wrap,'table'),head=add(table,'thead'),tr=add(head,'tr');
  headers.forEach(h=>add(tr,'th',h));
  const body=add(table,'tbody');
  rows.forEach(row=>{const r=add(body,'tr');row.forEach(v=>add(r,'td',v));});
}
function chart(parent,points,unit,bars=false,dotsOnly=false){
  const data=points.filter(p=>Number.isFinite(p.value));
  if(!data.length){message(parent,'No supported observations yet.');return;}
  const w=640,h=220,l=54,r=14,t=16,b=44,iw=w-l-r,ih=h-t-b;
  const values=data.map(p=>p.value+(bars&&Number.isFinite(p.extra)?p.extra:0));
  let lo=bars?0:Math.min(...values),hi=Math.max(...values);
  if(!bars){const pad=Math.max((hi-lo)*.12,1);lo-=pad;hi+=pad;}
  if(hi<=lo)hi=lo+1;
  const y=v=>t+(hi-v)/(hi-lo)*ih;
  const dateMs=d=>Date.parse(d+'T00:00:00Z');
  const first=dateMs(data[0].date),last=dateMs(data[data.length-1].date);
  const x=(p,i)=>bars?l+(i+.5)*iw/data.length:(last>first?l+(dateMs(p.date)-first)/(last-first)*iw:l+iw/2);
  const root=svg('svg',{viewBox:'0 0 '+w+' '+h,class:'chart',role:'img','aria-label':unit+' by observation date'});
  for(let i=0;i<=4;i++){const value=lo+(hi-lo)*i/4,py=y(value);root.append(svg('line',{x1:l,y1:py,x2:w-r,y2:py,class:'gridline'}));root.append(svg('text',{x:l-6,y:py+4,'text-anchor':'end',class:'axis'},num(value)));}
  const ticks=new Set([0,data.length-1]);for(let i=1;i<4;i++)ticks.add(Math.round((data.length-1)*i/4));
  [...ticks].sort((a,b)=>a-b).forEach(i=>root.append(svg('text',{x:x(data[i],i),y:h-16,'text-anchor':i===0?'start':i===data.length-1?'end':'middle',class:'axis'},data[i].date.slice(5))));
  if(bars){
    const bw=Math.max(1,Math.min(40,iw/data.length*.67));
    data.forEach((p,i)=>{const cx=x(p,i),rect=svg('rect',{x:cx-bw/2,y:y(p.value),width:bw,height:Math.max(0,y(0)-y(p.value)),class:'recorded-bar'});
      rect.append(svg('title',{},p.date+': '+num(p.value)+' '+unit));root.append(rect);
      if(Number.isFinite(p.extra)&&p.extra>0){const q=svg('rect',{x:cx-bw/2,y:y(p.value+p.extra),width:bw,height:y(p.value)-y(p.value+p.extra),class:'reported-bar'});q.append(svg('title',{},p.date+': '+num(p.extra)+' reported '+unit));root.append(q);}
    });
  }else{
    if(data.length>1&&!dotsOnly)root.append(svg('polyline',{points:data.map((p,i)=>x(p,i)+','+y(p.value)).join(' '),class:'observed-line'}));
    data.forEach((p,i)=>{const c=svg('circle',{cx:x(p,i),cy:y(p.value),r:3.5,class:'observed-dot'});c.append(svg('title',{},p.date+': '+num(p.value)+' '+unit+(p.seconds==null?'':' · '+p.seconds+' paired sec')));root.append(c);});
  }
  parent.append(root);
}
function weeklyPoints(weeks,key,extra=false){
  return weeks.filter(w=>Number.isFinite(w[key])).map(w=>({date:w.date,value:w[key],extra:extra?w.reportedMinutes:undefined}));
}
function consistencyPanel(parent,weeks){
  const p=panel(parent,'Consistency');
  message(p,'How regularly are you exercising?');
  add(p,'h3','Training time each week');
  chart(p,weeklyPoints(weeks,'activeMinutes',true),'min',true);
  const legend=add(p,'div',null,'legend');add(legend,'span','Recorded');add(legend,'span','Legacy reported','reported');
  add(p,'h3','Training days each week');
  chart(p,weeklyPoints(weeks,'trainingDays'),'days',true);
  message(p,'Only weeks with usable training records are shown.');
  detailTable(p,'consistency',['Week (UTC)','Recorded min','Legacy reported min','Training days','Workouts'],
    weeks.map(w=>[w.date,num(w.activeMinutes),num(w.reportedMinutes),num(w.trainingDays),num(w.rides)]),'Show weekly values');
}
function endurancePanel(parent,weeks){
  const p=panel(parent,'Endurance');
  message(p,'How long are your exercise sessions lasting?');
  add(p,'h3','Longest recorded session each week');
  const points=weeklyPoints(weeks,'longestActiveMinutes');
  chart(p,points,'min',true);
  message(p,'Recorded active duration, not a measure of continuous aerobic capacity.');
  detailTable(p,'endurance',['Week (UTC)','Minutes'],points.map(x=>[x.date,num(x.value)]));
}
const recoveryReferences={
  1:{max:50,low:12,typicalStart:16,typicalEnd:28,high:30,protocol:'Upright / active test cooldown',typical:'16–28 BPM',higher:'30–50+ BPM'},
  2:{max:60,low:22,typicalStart:25,typicalEnd:45,high:50,protocol:'Seated post-peak stress test',typical:'25–45 BPM',higher:'50–60+ BPM'}
};
const utcDay=()=>new Date().toISOString().slice(0,10);
function recoveryAge(date,today=utcDay()){
  const days=(Date.parse(today+'T00:00:00Z')-Date.parse(date+'T00:00:00Z'))/86400000;
  if(!Number.isInteger(days)||days<0)return 'Date unavailable';
  return days===0?'Today':days===1?'1 day ago':days+' days ago';
}
function recoveryScale(parent,minute,value,id){
  const ref=recoveryReferences[minute],metric=add(parent,'section',null,'recovery-value');
  add(metric,'h3',minute+'-minute drop (HRR'+minute+')');
  const width=400,left=9,right=391,span=right-left,x=v=>left+span*Math.max(0,Math.min(ref.max,v))/ref.max;
  const known=Number.isFinite(value),label=known?'You: '+num(value)+' BPM':'No reading';
  const root=svg('svg',{viewBox:'0 0 '+width+' 77',class:'recovery-scale',role:'img',
    'aria-label':minute+'-minute heart rate drop: '+(known?num(value)+' BPM':'unavailable')+'. Illustrative reference scale, not a clinical classification.'});
  const defs=svg('defs'),gradient=svg('linearGradient',{id,x1:'0%',x2:'100%',y1:'0%',y2:'0%'});
  const stops=['#f04461','#fb9250','#f4cf58','#38ce87','#429cf0','#9165e8'];
  stops.forEach((color,i)=>gradient.append(svg('stop',{offset:(100*i/(stops.length-1))+'%','stop-color':color})));
  defs.append(gradient);root.append(defs);
  root.append(svg('rect',{x:left,y:40,width:span,height:16,rx:8,fill:'url(#'+id+')'}));
  if(known){
    const px=x(value),bubbleWidth=114,bx=Math.max(left+bubbleWidth/2,Math.min(right-bubbleWidth/2,px));
    const color=value<=ref.low?'#fb795d':value<ref.typicalStart||value>ref.typicalEnd&&value<ref.high?'#f4cf58':value>=ref.high?'#63b4ff':'#66e59b';
    root.append(svg('path',{d:'M '+(bx-5)+' 26 L '+px+' 36 L '+(bx+5)+' 26 Z',fill:color}));
    root.append(svg('rect',{x:bx-bubbleWidth/2,y:3,width:bubbleWidth,height:25,rx:7,fill:'#17212b',stroke:color,'stroke-width':1.5}));
    root.append(svg('text',{x:bx,y:20,'text-anchor':'middle',class:'recovery-marker-text'},label));
    root.append(svg('circle',{cx:px,cy:48,r:8,fill:'#f8fafc',stroke:'#17212b','stroke-width':2}));
    root.append(svg('circle',{cx:px,cy:48,r:10,fill:'none',stroke:color,'stroke-width':2}));
  }else root.append(svg('text',{x:width/2,y:20,'text-anchor':'middle',class:'recovery-marker-text'},label));
  root.append(svg('text',{x:left,y:72,class:'recovery-tick'},'0'));
  root.append(svg('text',{x:right,y:72,'text-anchor':'end',class:'recovery-tick'},ref.max+'+ BPM'));
  metric.append(root);
  const legend=add(metric,'div',null,'recovery-legend');
  [['low','Clinical',ref.low+' BPM or less',ref.protocol],
    ['typical','Typical',ref.typical,''],
    ['higher','Athletic',ref.higher,'']].forEach(([kind,title,range,detail])=>{
    const item=add(legend,'div',null,'recovery-legend-item '+kind);
    add(item,'strong',title);add(item,'span',range);
    if(detail)add(item,'small',detail);
  });
  return metric;
}
function recoveryPanel(parent,recovery){
  const p=panel(parent,'Heart rate recovery',true);
  const entries=Object.entries(recovery||{}).flatMap(([context,points])=>{
    const match=context.match(/^([12]) min · (.+)$/);
    if(!match)return [];
    return list(points).filter(x=>Number.isFinite(x.value)).map(x=>({date:x.date,value:x.value,
      minute:Number(match[1]),context:match[2],native:match[2].startsWith('native raw HR · ')}));
  });
  const native=entries.filter(x=>x.native),source=native.length?native:entries;
  if(!source.length){message(p,'No supported cooldown readings yet.');return;}
  const date=source.map(x=>x.date).sort().pop(),groups=new Map();
  source.filter(x=>x.date===date).forEach(x=>{
    if(!groups.has(x.context))groups.set(x.context,new Map());
    groups.get(x.context).set(x.minute,x.value);
  });
  const age=add(p,'p','Latest '+(native.length?'native':'imported')+' recovery date · '+recoveryAge(date),'muted recovery-age');
  age.title=date+' (UTC)';
  let groupIndex=0;
  for(const [context,values] of groups){
    const block=add(p,'div',null,'recovery-group');
    add(block,'p',context,'muted recovery-context');
    const metrics=add(block,'div',null,'recovery-metrics');
    [1,2].forEach(minute=>recoveryScale(metrics,minute,values.get(minute),'hrr-scale-'+groupIndex+'-'+minute));
    groupIndex++;
  }
  const note=add(p,'small','Illustrative ranges, not clinical classifications. Test cutoffs depend on recovery protocol. Daily medians, not necessarily from one ride.','recovery-note');
  const link=add(note,'a',' Test reference');link.href='https://doi.org/10.1016/j.jacc.2008.05.003';
  link.target='_blank';link.rel='noopener noreferrer';
}
function recoveryDiagnostics(parent,recovery){
  const p=panel(parent,'Full cooldown HR recovery history',true),contexts=Object.entries(recovery||{});
  if(!contexts.length)message(p,'No supported cooldown readings.');
  contexts.forEach(([context,points])=>{add(p,'h3',context);chart(p,points,'BPM');detailTable(p,'recovery'+context,['Date','BPM drop'],points.map(x=>[x.date,num(x.value)]));});
  message(p,'Active-clock drops, not a clinical recovery test. Raw, trace, recorded and inferred cooldowns remain separate.');
}
function vo2Panel(parent,vo2){
  const p=panel(parent,'VO₂ max',true),rows=list(vo2?.historical),manual=vo2?.manual;
  const valid=rows.filter(r=>Number.isFinite(r.reportedEstimate)),latest=valid[valid.length-1];
  const labels={AGREES:'Estimator replay agrees',DIFFERS:'Replay differs',UNSUPPORTED:'Unsupported legacy report',INCONSISTENT:'Missing or inconsistent evidence'};
  const grid=add(p,'div',null,'recovery-metrics'),reported=add(grid,'section',null,'recovery-value'),entered=add(grid,'section',null,'recovery-value');
  add(reported,'h3','Historical assessment');
  if(latest){
    add(reported,'strong',num(latest.reportedEstimate)+' mL/kg/min','pilot-value');
    const age=add(reported,'p',recoveryAge(latest.date),'muted');age.title=new Date(latest.endedMs).toISOString();
    message(reported,(labels[latest.replay]||'Unverified report')+' · Reported, not independently calibrated');
    if(latest.fitQuality)message(reported,'Reported fit: '+latest.fitQuality);
  }else message(reported,'No historical estimate available.');
  add(entered,'h3','User-entered');
  if(Number.isFinite(manual?.value)){
    add(entered,'strong',num(manual.value)+' mL/kg/min','pilot-value');
    const date=new Date(manual.observedMs).toISOString(),age=add(entered,'p',recoveryAge(date.slice(0,10)),'muted');age.title=date;
    message(entered,'Manually entered in athlete profile · Unverified');
  }else message(entered,'Not set in athlete profile.');
  message(p,'Native assessment not enabled. Historical reports and user-entered values are separate; neither is a measured VO₂ max.');
  if(rows.length)detailTable(p,'vo2-history',['Date (UTC)','Reported mL/kg/min','Estimator','Protocol','Fit','Eligible stages','Replay'],
    rows.map(r=>[r.date,num(r.reportedEstimate),r.estimatorVersion??'—',r.protocolVersion??'—',r.fitQuality??'—',r.eligibleStages??'—',labels[r.replay]||'Unknown']),'Show historical assessments');
  if(vo2?.rejected)message(p,vo2.rejected+' historical assessment record(s) excluded for missing identity, date or report.');
}
function hrvPanel(parent,hrv){
  const p=panel(parent,'Pre-workout HRV',true);
  const daily=list(hrv?.daily),latest=daily[daily.length-1],baseline=hrv?.baseline||{};
  if(!latest){
    message(p,'No qualifying pre-workout HRV yet.');
    message(p,'Requires a compatible strap, stationary measurement and a completed workout. Missing or noisy data is not zero.');
    return;
  }
  const header=add(p,'div',null,'hrv-header'),value=add(header,'div');
  add(value,'strong',num(latest.rmssdMs)+' ms','pilot-value');
  message(value,'RMSSD · stationary pre-workout');
  const context=add(header,'div',null,'hrv-context');
  const age=add(context,'p',recoveryAge(latest.date),'muted');age.title=new Date(latest.endedMs).toISOString();
  add(context,'p',num(latest.meanHrBpm)+' BPM · '+num(latest.durationMs/1000)+'s');
  if(Number.isFinite(baseline.lowerMs)&&Number.isFinite(baseline.upperMs)){
    const range=add(p,'div',null,'hrv-baseline');
    const state={below:'Below usual',within:'Within personal range',above:'Above usual',unclassified:'Not classified'}[baseline.comparison]||'Not classified';
    add(range,'strong',state);
    message(range,'Personal range '+num(baseline.lowerMs)+'–'+num(baseline.upperMs)+' ms · '+baseline.days+' prior days');
    if(baseline.comparison!=='unclassified'){
      const max=Math.max(1,baseline.upperMs*1.25,latest.rmssdMs*1.1),x=v=>10+380*Math.max(0,Math.min(1,v/max));
      const root=svg('svg',{viewBox:'0 0 400 45',class:'hrv-range',role:'img','aria-label':state+'; personal range '+num(baseline.lowerMs)+' to '+num(baseline.upperMs)+' milliseconds'});
      root.append(svg('rect',{x:10,y:12,width:380,height:12,rx:6,class:'hrv-range-track'}));
      root.append(svg('rect',{x:x(baseline.lowerMs),y:12,width:Math.max(1,x(baseline.upperMs)-x(baseline.lowerMs)),height:12,rx:3,class:'hrv-range-band'}));
      root.append(svg('circle',{cx:x(latest.rmssdMs),cy:18,r:7,class:'hrv-marker'}));
      root.append(svg('text',{x:10,y:39,class:'recovery-tick'},'0'));
      root.append(svg('text',{x:390,y:39,'text-anchor':'end',class:'recovery-tick'},num(max)+' ms'));
      range.append(root);
    }
  }else message(p,'Building personal range · '+(baseline.days||0)+' / '+(hrv.minimumBaselineDays||10)+' prior measurement days');
  hrvChart(p,daily.slice(-60));
  if(Number.isFinite(latest.rollingMs))message(p,'7-day trend: '+num(latest.rollingMs)+' ms · '+latest.rollingDays+' measured days');
  message(p,'First qualifying reading per UTC date. Personal range uses the prior 28 days of log RMSSD; not a readiness score. Above usual is not necessarily better.');
}
function hrvChart(parent,daily){
  const w=640,h=220,l=54,r=14,t=16,b=44,iw=w-l-r,ih=h-t-b;
  const values=daily.flatMap(d=>[d.rmssdMs,d.rollingMs]).filter(Number.isFinite);
  if(!values.length)return;
  const lo=Math.max(0,Math.min(...values)-Math.max(1,(Math.max(...values)-Math.min(...values))*.12));
  const hi=Math.max(lo+1,Math.max(...values)+Math.max(1,(Math.max(...values)-Math.min(...values))*.12));
  const y=v=>t+(hi-v)/(hi-lo)*ih,first=Date.parse(daily[0].date+'T00:00:00Z'),last=Date.parse(daily[daily.length-1].date+'T00:00:00Z');
  const x=d=>last>first?l+(Date.parse(d.date+'T00:00:00Z')-first)/(last-first)*iw:l+iw/2;
  const root=svg('svg',{viewBox:'0 0 '+w+' '+h,class:'chart',role:'img','aria-label':'Daily pre-workout RMSSD and seven-day geometric mean in milliseconds'});
  for(let i=0;i<=4;i++){const v=lo+(hi-lo)*i/4,py=y(v);root.append(svg('line',{x1:l,y1:py,x2:w-r,y2:py,class:'gridline'}));root.append(svg('text',{x:l-6,y:py+4,'text-anchor':'end',class:'axis'},num(v)));}
  const ticks=new Set([0,daily.length-1]);for(let i=1;i<4;i++)ticks.add(Math.round((daily.length-1)*i/4));
  [...ticks].sort((a,b)=>a-b).forEach(i=>root.append(svg('text',{x:x(daily[i]),y:h-16,'text-anchor':daily.length===1?'middle':i===0?'start':i===daily.length-1?'end':'middle',class:'axis'},daily[i].date.slice(5))));
  let segment=[];
  function flush(){if(segment.length>1)root.append(svg('polyline',{points:segment.map(d=>x(d)+','+y(d.rollingMs)).join(' '),class:'hrv-trend-line'}));segment=[];}
  daily.forEach(d=>{
    if(!Number.isFinite(d.rollingMs)){flush();return;}
    if(segment.length&&Date.parse(d.date+'T00:00:00Z')-Date.parse(segment[segment.length-1].date+'T00:00:00Z')>86400000)flush();
    segment.push(d);
  });flush();
  daily.forEach(d=>{
    const c=svg('circle',{cx:x(d),cy:y(d.rmssdMs),r:4,class:'observed-dot'});
    c.append(svg('title',{},d.date+' · '+num(d.rmssdMs)+' ms'));root.append(c);
    if(Number.isFinite(d.rollingMs)){
      const q=svg('circle',{cx:x(d),cy:y(d.rollingMs),r:3,class:'hrv-trend-dot'});
      q.append(svg('title',{},d.date+' · 7-day trend '+num(d.rollingMs)+' ms'));root.append(q);
    }
  });
  parent.append(root);
  const legend=add(parent,'div',null,'legend');add(legend,'span','Daily RMSSD');add(legend,'span','7-day trend','hrv-trend-key');
}
function hrvDiagnostics(parent,hrv){
  const p=panel(parent,'Pre-workout HRV history',true),rows=list(hrv?.observations);
  if(!rows.length){message(p,'No qualifying HRV observations.');return;}
  detailTable(p,'hrv-history',['Recorded (UTC)','RMSSD ms','Mean HR BPM','RR seconds','Intervals','Pairs','Retransmits','Algorithm'],
    rows.map(r=>[new Date(r.endedMs).toISOString(),num(r.rmssdMs),num(r.meanHrBpm),num(r.durationMs/1000),r.intervals,r.pairs,r.retransmits,r.algorithm]),'Show all qualifying measurements');
  message(p,'Only completed, athlete-owned stationary observations. No exercise HRV or raw RR intervals.');
}
function observed(parent,title,series,bandUnit,unit,key){
  const p=panel(parent,title);
  if(!series.length){message(p,'No workload band has at least 60 paired seconds in a workout yet.');return;}
  const label=add(p,'label','Workload band '),select=add(label,'select');
  const holder=add(p,'div');
  const keys=series.map(s=>JSON.stringify([s.context,s.band]));
  series.forEach((s,i)=>{const o=add(select,'option',s.context+' · '+s.band+'–'+(s.band+9)+' '+bandUnit+' · '+s.points.length+' dates');o.value=keys[i];});
  select.value=keys.includes(selectedBands.get(key))?selectedBands.get(key):keys[0];
  function render(){
    selectedBands.set(key,select.value);holder.replaceChildren();
    const s=series[keys.indexOf(select.value)];if(!s)return;
    const points=list(s.points),mapped=points.map(x=>({date:x.date,value:x.mean,seconds:x.seconds}));
    chart(holder,mapped,unit);
    if(points.length){const first=points[0],last=points[points.length-1];add(holder,'strong','Observed: '+(points.length>1?num(first.mean)+' → ':'')+num(last.mean)+' '+unit);message(holder,points.length+' observed dates · latest '+last.seconds+'s paired');}
    detailTable(holder,key+select.value,['Date',unit,'Paired seconds'],points.map(x=>[x.date,num(x.mean),x.seconds]),'Show sample time');
  }
  select.addEventListener('change',render);render();
  message(p,'Observed work-phase or trimmed-ride averages. Variable cadence and effort can affect these values; not a fitness estimate or prescription.');
}
function controlled(parent,title,series,unit,empty,key){
  const p=panel(parent,title);
  if(!series){message(p,empty);return;}
  message(p,series.context+' · '+series.points.length+' observed dates');
  chart(p,series.points,unit);
  detailTable(p,key,['Date',unit],series.points.map(x=>[x.date,num(x.value)]));
}
function learning(value){
  const parent=byId('learning');parent.replaceChildren();add(parent,'h2','Your next workout');
  const l=value.learning||{},rec=l.recommendation,ready=l.recommendationStatus==='ready'&&rec;
  if(ready){add(parent,'h3',rec.name||rec.planId,'next-title');add(parent,'p',rec.reason);}
  else message(parent,l.recommendationStatus==='failed'?'Workout recommendation temporarily unavailable.':l.recommendationStatus==='empty'?'No workout recommendation available.':'Finding your next workout…');
  if(!l.adaptiveEnabled){message(parent,'Adaptive personalization is off.');return;}
  if(l.adaptiveStatus!=='ready'){message(parent,l.adaptiveStatus==='failed'?'Workout learning temporarily unavailable.':'Reviewing previous rides…');return;}
  const adjustments=list(l.adjustments);
  if(!adjustments.length){message(parent,'No supported workout adjustments yet. Keep riding to build your training history.');return;}
  const selected=ready?adjustments.find(a=>a.planId===rec.planId):null;
  if(selected){
    const metrics=add(parent,'div',null,'prescription-metrics');
    [['Duration',mins(selected.totalSec)+' min'],['Starting resistance','R'+selected.initialResistance],
      ['Target heart rate',selected.min+'–'+selected.max+' BPM']].forEach(([label,v])=>{
      const metric=add(metrics,'div',null,'prescription-value');add(metric,'strong',v);message(metric,label);
    });
    message(parent,'Personalized workout settings');
  }else if(ready)message(parent,'No personalized adjustments for this workout yet.');
  const details=add(parent,'details');details.open=detailsState.get('learning-details')||false;
  details.addEventListener('toggle',()=>detailsState.set('learning-details',details.open));
  add(details,'summary','Personalization details');
  const group=add(details,'div',null,'adjustments');
  adjustments.forEach(a=>{const card=add(group,'article',null,'adjustment');add(card,'h3',a.name);
    add(card,'p','Duration: '+mins(a.catalogTotalSec)+' → '+mins(a.totalSec)+' min');
    add(card,'p','Starting resistance: R'+a.catalogInitialResistance+' → R'+a.initialResistance);
    add(card,'p','HR target: '+a.min+'–'+a.max+' BPM');message(card,a.explanation);});
}
function aerobicPanel(parent,pilot){
  const p=panel(parent,'Aerobic performance · experimental',true);
  if(!pilot){message(p,'Pilot data unavailable.');return;}
  const rides=list(pilot.rides),goal=pilot.feasibilityRides,freestyle=rides.filter(r=>r.freestyle).length;
  message(p,'How much power can you produce at a comparable heart rate?');
  message(p,'Estimated reported cycling power at '+pilot.referenceHr+' BPM.');
  message(p,'Work minutes '+(pilot.startSecond/60)+'–'+(pilot.endSecond/60)+'; up to '+(pilot.maxPausedSeconds??60)+' seconds total paused. Only supported continuous segments are used.');
  if(!pilot.equipmentConfirmed)message(p,'Confirm the current bike equipment period in Athlete Profile to begin collecting observations.');
  if(rides.length){
    const latest=rides[rides.length-1];
    add(p,'strong',num(latest.watts)+' W','pilot-value');
    message(p,'Latest qualifying ride · '+latest.date+' · '+(latest.freestyle?'Freestyle':'Structured'));
    const daily=new Map();
    rides.forEach(r=>{if(!daily.has(r.date))daily.set(r.date,[]);daily.get(r.date).push(r.watts);});
    const points=[...daily].sort((a,b)=>a[0].localeCompare(b[0])).map(([date,values])=>{
      const sorted=values.slice().sort((a,b)=>a-b),m=Math.floor(sorted.length/2);
      return {date,value:sorted.length%2?sorted[m]:(sorted[m-1]+sorted[m])/2};
    });
    chart(p,points,'W',false,true);
    detailTable(p,'aerobic-observations',['Date (UTC)','Ride','Estimated W','Cadence RPM','Minutes','Paired seconds','HR range','Fit R²','Fit error W'],
      rides.map(r=>[r.date,r.freestyle?'Freestyle':'Structured',num(r.watts),num(r.meanCadence),r.minutes,r.pairedSeconds,
        num(r.hrMin)+'–'+num(r.hrMax),num(r.fitR2),num(r.rmseWatts)]),'Show observation details');
  }else message(p,'No qualifying rides yet. Continue ordinary rides; a fixed reference must be supported by the recorded heart rate.');
  add(p,'p',rides.length+' qualifying rides · '+new Set(rides.map(r=>r.date)).size+' training dates · '+freestyle+' Freestyle');
  if(rides.length<goal){
    const progress=add(p,'progress');progress.max=goal;progress.value=rides.length;
    progress.setAttribute('aria-label','Pilot feasibility checkpoint');
    message(p,rides.length+' / '+goal+' rides toward the initial feasibility checkpoint.');
  }else message(p,'Initial ride-count checkpoint reached. Reliability still needs review.');
  message(p,'Early observations only. No fitness trend or percentage change is established. Cadence effects remain unresolved.');
  detailTable(p,'aerobic-exclusions',['Reason','Rides'],Object.entries(pilot.reasons||{}),'Show pilot exclusions');
}
function renderCharts(value){
  const summary=byId('summary'),primary=byId('primary'),diag=byId('diagnostic-content');
  summary.replaceChildren();primary.replaceChildren();diag.replaceChildren();
  const weeks=list(value.weeks),latest=weeks[weeks.length-1];
  const weekLabel=latest?'Week of '+latest.date+' (UTC)':'No recorded training';
  [['Training time',latest?num(latest.activeMinutes)+' min':'—',weekLabel+(latest&&latest.reportedMinutes>0?' · +'+num(latest.reportedMinutes)+' legacy min':'')],
   ['Training days',latest?num(latest.trainingDays):'—',weekLabel],
   ['Longest session',latest&&Number.isFinite(latest.longestActiveMinutes)?num(latest.longestActiveMinutes)+' min':'—',weekLabel]].forEach(([name,v,caption])=>{
    const p=add(summary,'div',null,'metric');message(p,name);add(p,'strong',v);add(p,'small',caption);
  });
  aerobicPanel(primary,value.aerobicPerformance);
  endurancePanel(primary,weeks);
  consistencyPanel(primary,weeks);
  recoveryPanel(primary,value.recovery);
  hrvPanel(primary,value.hrv);
  vo2Panel(primary,value.vo2);
  observed(diag,'Observed HR at reported power',list(value.observed?.heartRate),'W','BPM','hr-band');
  observed(diag,'Observed power at heart rate',list(value.observed?.power),'BPM','W','power-band');
  recoveryDiagnostics(diag,value.recovery);
  hrvDiagnostics(diag,value.hrv);
  controlled(diag,'HR at matched reported workload',value.hrAtLoad,'BPM','Not enough comparable settled observations.','controlled-hr');
  controlled(diag,'Reported workload at matched HR',value.loadAtHr,'W','Not enough comparable settled observations.','controlled-power');
  controlled(diag,'HR drift at steady reported workload',value.drift,'BPM','No comparable imported ten-minute holds. Native drift is not yet calculated.','drift');
  const zones=panel(diag,'Reported HR zone distribution');
  if(!value.zoneRides)message(zones,'No internally consistent reported zone totals.');
  else list(value.zoneMinutes).forEach((m,i)=>add(zones,'p','Z'+(i+1)+' · '+num(m)+' min'));
  message(zones,'Imported reported zones only. Native zone totals are not yet available. Missing HR time is not a zone.');
  const evidence=panel(diag,'Evidence coverage',true);
  add(evidence,'p',weeks.reduce((a,w)=>a+w.rides,0)+' / '+value.rides+' workouts with usable duration');
  add(evidence,'p',value.nativeRides+' native bike rides · '+value.importedRides+' assigned imported workouts');
  add(evidence,'p',value.matchedWindows+' settled windows · '+value.algorithm);
  message(evidence,'Sources remain separate; reported power is not calibrated. No prescription authority.');
  detailTable(evidence,'exclusions',['Reason','Count'],Object.entries(value.reasons||{}),'Show exclusions');
}
function setStatus(text,loading=false){
  byId('status').textContent=text;
  byId('loading-spinner').hidden=!loading;
  byId('dashboard').setAttribute('aria-busy',String(loading));
}
let exporting=false;
function exportControls(){
  const disabled=!lastSnapshot||exporting;
  byId('export-csv').disabled=disabled;
  byId('export-json').disabled=disabled;
}
function exportStatus(text){
  const status=byId('export-status');status.textContent=text;status.hidden=!text;
}
async function exportSnapshot(format){
  if(!lastSnapshot||exporting)return;
  const expected=lastSnapshot,requestGeneration=generation;
  const unchanged=()=>requestGeneration===generation&&lastSnapshot&&lastSnapshot.revision===expected.revision&&
    lastSnapshot.generatedWallMs===expected.generatedWallMs&&lastSnapshot.athleteName===expected.athleteName;
  exporting=true;exportControls();exportStatus('Preparing '+format.toUpperCase()+'…');
  try{
    const response=await fetch('/api/v1/progression/export.'+format,{cache:'no-store',credentials:'omit',redirect:'error'});
    if(!unchanged()){exportStatus('Progression changed. Export again after it loads.');return;}
    if(response.status===202){exportStatus('Analysis is still running. Export again when the charts are ready.');return;}
    if(!response.ok)throw Error('Export unavailable');
    if(response.headers.get('X-Fitbaus-Snapshot-Revision')!==String(expected.revision)||
      response.headers.get('X-Fitbaus-Snapshot-Generated')!==String(expected.generatedWallMs)){
      exportStatus('A newer snapshot is available. Refresh and export again.');return;
    }
    const blob=await response.blob();
    if(!unchanged()){exportStatus('Progression changed. Export again after it loads.');return;}
    const url=URL.createObjectURL(blob),link=el('a');
    link.href=url;link.download='fitbaus-progression-'+new Date(expected.generatedWallMs).toISOString().slice(0,10)+'.'+format;
    document.body.append(link);link.click();link.remove();
    setTimeout(()=>URL.revokeObjectURL(url),1000);
    exportStatus(format.toUpperCase()+' download started.');
  }catch(e){exportStatus('Unable to export progression. Try again.');}
  finally{exporting=false;exportControls();}
}
function clear(){
  lastSnapshot=null;lastChartKey='';lastLearningKey='';selectedBands.clear();detailsState.clear();
  byId('athlete').textContent='Current console athlete';
  ['learning','summary','primary','diagnostic-content'].forEach(id=>byId(id).replaceChildren());
  byId('dashboard').hidden=true;byId('diagnostics').open=false;
  exportControls();
}
function render(value){
  const chartKey=JSON.stringify([utcDay(),value.athleteName,value.revision,value.generatedWallMs,value.algorithm,value.weeks,value.observed,value.aerobicPerformance,value.recovery,value.hrv,value.vo2,value.zoneMinutes,value.zoneRides,value.hrAtLoad,value.loadAtHr,value.drift,value.reasons,value.rides,value.nativeRides,value.importedRides,value.matchedWindows]);
  if(lastSnapshot&&lastSnapshot.athleteName!==value.athleteName){selectedBands.clear();detailsState.clear();byId('diagnostics').open=false;}
  if(chartKey!==lastChartKey){renderCharts(value);lastChartKey=chartKey;}
  const learningKey=JSON.stringify([value.athleteName,value.learning]);
  if(learningKey!==lastLearningKey){learning(value);lastLearningKey=learningKey;}
  lastSnapshot=value;byId('athlete').textContent=value.athleteName;byId('dashboard').hidden=false;
  exportControls();
  setStatus('Snapshot calculated '+new Date(value.generatedWallMs).toLocaleString()+' · '+value.algorithm);
}
function schedule(id,ms){clearTimeout(timer);timer=setTimeout(()=>load(id),ms);}
async function load(id){
  if(id!==generation||document.hidden)return;
  if(!lastSnapshot)setStatus('Reading training history…',true);
  controller=new AbortController();
  try{
    const response=await fetch('/api/v1/progression',{cache:'no-store',credentials:'omit',redirect:'error',signal:controller.signal});
    if(id!==generation)return;
    if(response.status===202){clear();setStatus('Analyzing training history. Please wait…',true);schedule(id,2000);return;}
    if(!response.ok){clear();setStatus('Progression temporarily unavailable. Refresh to retry.');schedule(id,15000);return;}
    const value=await response.json();
    if(id!==generation)return;
    if(value.schemaVersion!==1||value.status!=='ready')throw Error('Unsupported snapshot');
    render(value);schedule(id,10000);
  }catch(e){if(id===generation){clear();setStatus('Unable to load progression. Refresh to retry.');schedule(id,15000);}}
}
function refresh(){generation++;clearTimeout(timer);if(controller)controller.abort();setStatus(lastSnapshot?'Checking for updates…':'Reading training history…',true);load(generation);}
byId('refresh').addEventListener('click',refresh);
byId('export-csv').addEventListener('click',()=>exportSnapshot('csv'));
byId('export-json').addEventListener('click',()=>exportSnapshot('json'));
document.addEventListener('visibilitychange',()=>{if(document.hidden){generation++;clearTimeout(timer);if(controller)controller.abort();clear();}else refresh();});
refresh();
