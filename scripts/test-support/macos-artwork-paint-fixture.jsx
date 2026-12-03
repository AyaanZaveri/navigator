import React from 'react';
import {createRoot} from 'react-dom/client';
import {HomeHero} from '../../components/home-hero';
import {MediaSection} from '../../components/media-section';
import {SeasonEpisodes} from '../../components/season-episodes';
import {installRetainedHomeWheel} from '../../lib/media/retained-rail-wheel';
import layout from '../../components/layout-content.module.css';

const wait=ms=>new Promise(r=>setTimeout(r,ms));
const frame=()=>new Promise(requestAnimationFrame);
const origin=location.origin;
const art=i=>origin+'/art/image'+i+(window.__ART_EXT||'.svg');
const items=Array.from({length:20},(_,i)=>({id:'tt'+(100+i),type:'series',name:'Title '+(i+1),background:art(i),poster:art(i),logo:origin+'/art/logo'+i+'.svg',seasonNumber:1,episodeNumber:i+1,progressPercent:40,resumePositionTicks:600,resumeDurationSeconds:1200,description:'A colorful scene for recording paint behavior.'}));
const videos=Array.from({length:8},(_,i)=>({id:'tt900:1:'+(i+1),title:'Episode title '+(i+1),season:1,episode:i+1,thumbnail:art(30+i),overview:'Every word of the episode description should remain visible throughout the artwork reveal.',runtime:45,released:'2025-01-01'}));
const root=createRoot(document.querySelector('#fixture'));
let phase='initial', start=performance.now(), running=true;
const phases=[],frames=[],input=[],canvasEvents=[];
for(const type of ['contextlost','contextrestored']){
  document.addEventListener(type,event=>{
    const target=event.target;
    if(!(target instanceof HTMLCanvasElement))return;
    canvasEvents.push({type,phase,ms:Math.round(performance.now()-start),profile:target.dataset.artworkGlass||'episode',index:target.closest('[data-continue-watching-index]')?.dataset.continueWatchingIndex});
  },true);
}
async function native(action, element, {horizontal=.5,vertical=.5}={}) {
  const rect=element.getBoundingClientRect();
  const x=Math.round(Math.max(0,Math.min(innerWidth-1,rect.left+rect.width*horizontal)));
  const y=Math.round(Math.max(0,Math.min(innerHeight-1,rect.top+rect.height*vertical)));
  const status=await (await fetch('/input?'+new URLSearchParams({action,x,y}))).text();
  input.push({action,status,phase,x,y});
  return status;
}
const mark=name=>{phase=name;phases.push({name,ms:Math.round(performance.now()-start)});document.querySelector('#phase').textContent=name};
const box=e=>{const r=e.getBoundingClientRect();return [r.x,r.y,r.width,r.height].map(Math.round)};
const describe=e=>{const s=getComputedStyle(e);return {box:box(e),opacity:s.opacity,visibility:s.visibility,display:s.display}};
const sample=()=>{
  if(!running)return;
  const page=document.querySelector('#page'),rail=document.querySelector('[data-resume-rail]');
  const cards=[...document.querySelectorAll('[data-continue-watching]')];
  const visible=cards.filter(c=>{const r=c.getBoundingClientRect();return r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight});
  const episodes=[...document.querySelectorAll('[data-episode-id]')].filter(c=>{const r=c.getBoundingClientRect();return r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight});
  frames.push({ms:Math.round(performance.now()-start),phase,scroll:page?.scrollTop||0,left:rail?.scrollLeft||0,count:cards.length,
    cards:visible.map(c=>({index:Number(c.closest('[data-continue-watching-index]')?.dataset.continueWatchingIndex),pressed:c.querySelector('[data-pressed]')?.dataset.pressed==='true',box:box(c),images:[...c.querySelectorAll('img')].map(i=>({complete:i.complete,width:i.naturalWidth,state:i.dataset.artworkState,...describe(i)})),blur:[...c.querySelectorAll('[data-resume-blur],[data-artwork-glass]')].map(p=>({ready:p.dataset.glassPainted||p.dataset.blurReady||null,...describe(p),filter:p.firstElementChild?getComputedStyle(p.firstElementChild).filter:'none'}))})),
    episodes:episodes.map(c=>({box:box(c),title:describe(c.querySelector('h3')),material:c.querySelector('[data-material-reveal],[data-material-pending]')?.dataset,canvas:c.querySelector('canvas')?describe(c.querySelector('canvas')):null})),
    hero:[...document.querySelectorAll('[data-hero-backdrop-active=true]')].map(describe)});
  requestAnimationFrame(sample);
};
async function main(){
  await wait(1000);mark('episode-cold');
  root.render(<main id="page" data-page-scroll className={layout.viewport}><div id="episode-section"><SeasonEpisodes showId="tt900" prefetchedVideos={videos} prefetchedComplete previewPlayback currentSeasonNumber={1}/></div></main>);
  requestAnimationFrame(sample);
  await wait(2500);
  mark('episode-settled');await wait(700);
  if(!document.querySelector('[data-episode-id]'))throw Error('Episode fixture did not render');
  if(!document.querySelector('[data-glass-ready]'))throw Error('Episode derivative did not paint');
  mark('episode-native-hover');
  const episodeCards=[...document.querySelectorAll('[data-episode-id]')];
  for(const card of episodeCards.slice(0,2)){
    await native('hover',card);await wait(350);
  }
  mark('episode-native-press');await native('press',document.querySelector('[data-episode-id]'));
  mark('home-cold');
  root.render(<main id="page" data-page-scroll className={layout.viewport}><HomeHero items={items.slice(0,4)} resume={{slide:'series:tt100',rotation:false}}/><div className="fixture-rows"><MediaSection sectionName="Continue Watching" mediaItems={items} continueWatching/><div className="fixture-spacer"/></div></main>);
  await wait(2700);
  const page=document.querySelector('#page'),rail=document.querySelector('[data-resume-rail]');
  if(!page||!rail)throw Error('Missing Home rail');
  const stopHomeWheel=installRetainedHomeWheel(page);
  const row=rail.closest('section');
  page.scrollTop=row.offsetTop-24;
  mark('resume-settled');await wait(900);
  const allCards=[...rail.querySelectorAll('[data-continue-watching]')];
  if(allCards.length!==20)throw Error('Continue Watching did not retain all 20 cells');
  if(!allCards.every(c=>c.querySelector('[data-resume-wordmark]')?.dataset.artworkState==='ready'))throw Error('Offscreen wordmarks were not decoded before scrolling');
  if(!allCards.every(c=>c.querySelectorAll('[data-resume-blur][data-blur-ready]').length===2))throw Error('Not all resume blur layers decoded');
  // The first card can have different retained backing from later cards.
  // Exercise both initially visible and previously offscreen cards, and
  // distinguish native body presses from Play-button clicks.
  for(const index of [0,1,2,6,allCards.length-1]){
    const card=allCards[index];
    rail.scrollLeft+=card.getBoundingClientRect().left-rail.getBoundingClientRect().left-4;
    mark('resume-position-'+index);await wait(300);
    const pointer=type=>card.dispatchEvent(new PointerEvent(type,{pointerType:'mouse',button:0,isPrimary:true,bubbles:true}));
    mark('resume-press-'+index);
    for(let i=0;i<2;i++){pointer('pointerdown');await wait(170);pointer('pointerup');await wait(260)}
    mark('resume-native-press-'+index);await native('press',card,{horizontal:.2,vertical:.3});
  }
  rail.scrollLeft=0;await wait(200);
  mark('native-horizontal');await native('horizontal',rail);await wait(250);rail.scrollLeft=0;await wait(150);
  mark('horizontal-fast');
  for(const x of [0,1500,2600,4300,6500,3000,0,5500,0]){rail.scrollLeft=x;await wait(110)}
  await wait(750);mark('horizontal-sweep');
  for(let i=0;i<60;i++){rail.scrollLeft=i*110;await frame()}
  for(let i=60;i>=0;i--){rail.scrollLeft=i*110;await frame()}
  mark('vertical-fast');
  for(const y of [0,1500,0,row.offsetTop-24,1800,0,row.offsetTop-24,0]){page.scrollTop=y;await wait(150)}
  mark('native-vertical');await native('vertical',page);await wait(250);page.scrollTop=0;
  mark('hero-settled');await wait(900);
  // Reproduce the return from far down the Home page after WebKit has had
  // time to release offscreen image surfaces.
  const retainedHero=document.querySelector('[data-hero-backdrop-active=true]');
  mark('idle-away');page.scrollTop=page.scrollHeight;await wait(7000);
  mark('idle-return');await native('up',page);await wait(1500);
  if(page.scrollTop>1){
    // Keep the fallback distinct in the recording if real input did not
    // reach the top (for example, CI lacks event-posting permission).
    mark('idle-return-programmatic');page.scrollTop=0;await wait(500);
  }
  mark('hero-return-settled');await wait(400);
  if(document.querySelector('[data-hero-backdrop-active=true]')!==retainedHero)throw Error('Returning to Home replaced the settled hero');
  if(!allCards.every((card,index)=>rail.querySelectorAll('[data-continue-watching]')[index]===card&&card.querySelector('[data-prefetch-artwork]')?.dataset.artworkState==='ready'&&card.querySelectorAll('[data-resume-blur][data-blur-ready]').length===2))throw Error('Returning to Home lost decoded resume artwork');
  stopHomeWheel();
  running=false;
  return {ok:true,frames,phases,input,canvasEvents,reducedTransparency:matchMedia('(prefers-reduced-transparency: reduce)').matches,userAgent:navigator.userAgent};
}
main().catch(error=>({ok:false,error:String(error.stack||error),frames,phases})).then(report=>window.ipc.postMessage(JSON.stringify(report)));
