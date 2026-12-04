// Home-like scroll benchmark. The same bundle runs in Safari, Chrome, Edge,
// WKWebView and WebView2; scripts/test-scroll-fps.mjs selects the variant.
import React from 'react';
import {createRoot} from 'react-dom/client';
import {HomeHero} from '../../components/home-hero';
import {MediaSection} from '../../components/media-section';
import {installRetainedHomeWheel} from '../../lib/media/retained-rail-wheel';
import {smoothScrollBy} from '../../lib/smooth-scroll';
import layout from '../../components/layout-content.module.css';
import '../../components/desktop/native-playback.css';

const params=new URLSearchParams(location.search);
const wait=ms=>new Promise(r=>setTimeout(r,ms));
const frame=()=>new Promise(requestAnimationFrame);
const art=(kind,i)=>location.origin+'/art/'+kind+i+'.jpg';
const item=(row,i)=>({id:'tt'+(row*100+i),type:i%2?'series':'movie',name:'Title '+row+'-'+i,
  poster:art('poster',row*20+i),background:art('backdrop',row*20+i),logo:location.origin+'/art/logo'+i+'.svg',
  seasonNumber:1,episodeNumber:i+1,progressPercent:40,resumePositionTicks:600,resumeDurationSeconds:1200,
  description:'A textured scene for measuring scroll and paint cost.'});
const resume=Array.from({length:12},(_,i)=>item(0,i));
const rows=Array.from({length:12},(_,row)=>Array.from({length:18},(_,i)=>item(row+1,i)));

function Fixture(){
  return <main id="page" data-page-scroll className={layout.viewport}>
    <div>
      <HomeHero items={resume.slice(0,4)} resume={{slide:'series:tt0',rotation:false}}/>
      <div className="fixture-rows">
        <MediaSection sectionName="Continue Watching" mediaItems={resume} continueWatching/>
        {rows.map((items,row)=><MediaSection key={row} sectionName={'Catalog '+(row+1)} mediaItems={items}/>)}
      </div>
    </div>
  </main>;
}

const percentile=(values,p)=>{
  if(!values.length)return 0;
  const sorted=[...values].sort((a,b)=>a-b);
  return sorted[Math.min(sorted.length-1,Math.floor(p*(sorted.length-1)))];
};
const round=(value,digits=1)=>Math.round(value*10**digits)/10**digits;

// Samples every rendering update. Stats cover only frames where the page was
// moving, so the idle tail after a gesture does not inflate the result.
async function measure(name,page,drive){
  const samples=[],wheel=[];
  const onWheel=event=>wheel.push(event.timeStamp);
  window.addEventListener('wheel',onWheel,{passive:true,capture:true});
  let sampling=true;
  const sample=time=>{if(!sampling)return;samples.push([time,page.scrollTop]);requestAnimationFrame(sample)};
  requestAnimationFrame(sample);
  const driven=await drive();
  // Wait for the scroll to start (an animated scroll can begin a few frames
  // late), then until it has been still for 400 ms (momentum done).
  let last=page.scrollTop;
  const start=performance.now();
  while(page.scrollTop===last&&performance.now()-start<2000)await frame();
  let still=performance.now();last=page.scrollTop;
  const deadline=performance.now()+8000;
  while(performance.now()-still<400&&performance.now()<deadline){
    await frame();
    if(page.scrollTop!==last){last=page.scrollTop;still=performance.now()}
  }
  sampling=false;
  window.removeEventListener('wheel',onWheel,{capture:true});
  const moving=[];
  for(let i=1;i<samples.length;i++){
    const [t,y]=samples[i],[t0,y0]=samples[i-1];
    moving.push({dt:t-t0,dy:y-y0});
  }
  const first=moving.findIndex(f=>f.dy!==0);
  const lastMoving=moving.findLastIndex(f=>f.dy!==0);
  const active=first<0?[]:moving.slice(first,lastMoving+1);
  const intervals=active.map(f=>f.dt);
  const duration=intervals.reduce((a,b)=>a+b,0);
  const vsync=percentile(moving.map(f=>f.dt),.25)||16.7;
  const updates=active.filter(f=>f.dy!==0).length;
  // Velocity judder: how unevenly the page advances between consecutive
  // rendered frames. Smooth native scrolling changes speed gradually.
  const velocity=active.filter(f=>f.dt>0).map(f=>Math.abs(f.dy)/f.dt);
  const steps=velocity.slice(1).map((v,i)=>Math.abs(v-velocity[i]));
  const meanVelocity=velocity.reduce((a,b)=>a+b,0)/(velocity.length||1);
  return {
    name,driven,
    distance:round(Math.abs(samples.at(-1)?.[1]-samples[0]?.[1]||0),0),
    travel:round(active.reduce((a,f)=>a+Math.abs(f.dy),0),0),
    durationMs:round(duration,0),
    frames:active.length,
    fps:round(duration?active.length*1000/duration:0),
    scrollUpdatesPerSecond:round(duration?updates*1000/duration:0),
    stalledFrames:active.filter(f=>f.dy===0).length,
    vsyncMs:round(vsync,2),
    meanFrameMs:round(duration/(active.length||1),2),
    p95FrameMs:round(percentile(intervals,.95),2),
    maxFrameMs:round(Math.max(0,...intervals),2),
    droppedFrames:intervals.reduce((a,dt)=>a+Math.max(0,Math.round(dt/vsync)-1),0),
    judder:round(meanVelocity?(steps.reduce((a,b)=>a+b,0)/(steps.length||1))/meanVelocity:0,3),
    wheelEvents:wheel.length,
  };
}

async function native(action){
  const x=Math.round(screenX+outerWidth/2), y=Math.round(screenY+(outerHeight-innerHeight)+innerHeight/2);
  const query=new URLSearchParams({action,x,y,dpr:devicePixelRatio});
  return (await fetch('/input?'+query)).text();
}

async function main(){
  const root=createRoot(document.querySelector('#fixture'));
  root.render(<Fixture/>);
  await wait(500);
  const page=document.querySelector('#page');
  if(!page)throw Error('Fixture page did not render');
  if(params.get('wheel')==='js')installRetainedHomeWheel(page);
  // Load and decode every row once, then return to the top, as a user would
  // after the catalog has arrived.
  for(let y=0;y<=page.scrollHeight;y+=600){page.scrollTop=y;await wait(60)}
  const deadline=performance.now()+12000;
  while(performance.now()<deadline&&[...document.images].some(i=>!i.complete))await wait(100);
  page.scrollTop=0;await wait(1500);
  const results=[];
  const inputs=[];
  // Native input reaches the engine's real wheel path. It is retried in the
  // other direction so each run measures both a flick down and a flick back up.
  for(const direction of ['down','up']){
    results.push(await measure('wheel-'+direction,page,async()=>{
      const status=await native('flick-'+direction);inputs.push(status);return status;
    }));
    await wait(600);
  }
  page.scrollTop=0;await wait(400);
  // A long engine-native animated scroll. In WebKit and Chromium this runs
  // on the scrolling thread or compositor when the page allows it.
  results.push(await measure('smooth-scroll',page,async()=>{page.scrollBy({top:4200,behavior:'smooth'});return 'ok'}));
  await wait(400);
  // The app's animated scroll helper. The macOS app animates it per frame;
  // other engines pass through to their own smooth scrolling.
  // CI machines may prefer reduced motion, where the helper jumps instead.
  // Measure the animated path the app uses for everyone else.
  results.push(await measure('app-smooth-scroll',page,async()=>{
    const matchMedia=window.matchMedia;
    window.matchMedia=query=>query.includes('reduced-motion')?{matches:false}:matchMedia.call(window,query);
    try{smoothScrollBy(page,{top:-4200})}finally{window.matchMedia=matchMedia}
    return 'ok';
  }));
  await wait(400);
  page.scrollTop=page.scrollHeight;await wait(400);
  // Main-thread scrolling at a fixed speed: isolates paint and raster cost.
  results.push(await measure('main-thread-scroll',page,async()=>{
    for(let i=0;i<150;i++){page.scrollTop-=28;await frame()}
    return 'ok';
  }));
  return {ok:true,results,inputs,
    images:document.images.length,
    scrollHeight:page.scrollHeight,
    viewport:[innerWidth,innerHeight,devicePixelRatio],
    nativeInfo:window.__nativeInfo||null,
    focused:document.hasFocus(),visibility:document.visibilityState,
    reducedMotion:matchMedia('(prefers-reduced-motion: reduce)').matches,
    userAgent:navigator.userAgent};
}

main().catch(error=>({ok:false,error:String(error.stack||error)})).then(report=>{
  window.scrollFpsReport=report;
  window.ipc?.postMessage(JSON.stringify(report));
  // Browsers opened without WebDriver report through the fixture server.
  fetch('/report',{method:'POST',body:JSON.stringify(report)}).catch(()=>{});
  document.querySelector('#phase').textContent=report.ok?'Done':'Failed';
});
