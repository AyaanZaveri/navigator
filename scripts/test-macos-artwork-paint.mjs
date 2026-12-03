// Native WKWebView pixel recording of actual Home and season components.
import assert from 'node:assert/strict';
import { spawn, execFileSync, execFile } from 'node:child_process';
import { createServer } from 'node:http';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify } from 'node:util';
import { build } from 'esbuild';
import postcss from 'postcss';
import tailwind from '@tailwindcss/postcss';

const output = resolve(process.argv[2] || 'artwork-paint-results');
await mkdir(output, { recursive: true });
const mocks = {
  '@/components/metadata-preload': 'export const useMetadataIntent=()=>({start(){},cancel(){}});export const useSeasonMetadataIntent=()=>()=>{}',
  '@/lib/media/playback-details': 'export const projectPlaybackDetails=x=>x',
  '@/lib/preload-tools': 'export const preloadPlayer=()=>{}',
  '@/components/home-palette-provider': 'export const useHomePaletteScene=()=>null',
  '@/components/home-snapshot-provider': 'export const useHomeHeroSnapshot=()=>null',
  '@/lib/artwork': 'export const mediaArtwork=x=>x;export const backdropVariantUrl=x=>x;export const publicArtworkUrl=x=>x;export const episodeThumbnailUrl=x=>x;export const episodeHeroStillUrl=x=>x;export const artworkSampleUrl=x=>x',
  '@/components/intent-link': 'export const IntentLink=({children,...props})=><a {...props} onClick={e=>e.preventDefault()}>{children}</a>',
  '@/contexts/MediaPlayerContext': 'export const usePlaybackActions=()=>({playMedia(){},setIsPlayerVisible(){}})',
  '@/contexts/account-context': 'export const useAccountAccess=()=>({authenticated:true})',
  '@/contexts/settings-context': 'export const useSettings=()=>({playbackPreferences:{openStreamsOnEpisodeSelect:false}})',
  '@/components/watched-indicator': 'export const WatchedIndicator=()=>null',
  '@/components/media-card-menu': 'export const MediaCardMenu=({children})=>children',
  '@/components/continue-watching-warmup': 'export const useContinueWatchingWarmup=()=>null',
  '@/lib/media/series-season': 'export const acquireSeriesSeason=()=>{throw Error("unexpected season fetch")};export const peekSeriesSeason=()=>null',
  '@/app/actions/tv-shows': 'export const fetchSeasons=async()=>[];export const fetchEpisodes=async()=>[]',
};
const { outputFiles } = await build({
  entryPoints: ['scripts/test-support/macos-artwork-paint-fixture.jsx'],
  bundle:true, platform:'browser', format:'esm', jsx:'automatic', write:false,
  outfile:'fixture.js',external:['/logo/*'],
  plugins:[{name:'fixture-integrations',setup(plugin){
    plugin.onResolve({filter:/^@\//}, ({path})=>Object.hasOwn(mocks,path)?{path,namespace:'mock'}:undefined);
    plugin.onResolve({filter:/^\.\/artwork$/}, ({importer})=>importer.endsWith('/lib/episode-glass-client.ts')?{path:'@/lib/artwork',namespace:'mock'}:undefined);
    plugin.onLoad({filter:/.*/,namespace:'mock'},({path})=>({contents:mocks[path],loader:'jsx',resolveDir:process.cwd()}));
  }}],
});
const js=outputFiles.find(f=>f.path.endsWith('.js')).text;
const componentCss=outputFiles.find(f=>f.path.endsWith('.css')).text;
const {css:globalCss}=await postcss([tailwind()]).process(await readFile('app/globals.css','utf8'),{from:resolve('app/globals.css')});
const worker=(await build({entryPoints:['lib/episode-glass.worker.ts'],bundle:true,format:'esm',write:false})).outputFiles[0].text;
const useJpeg=process.env.FIXTURE_JPEG==='1';
const html=`<!doctype html><html class="dark" data-native-platform="macos"><head><meta charset="utf-8"><style>${globalCss}\n${componentCss}
body{margin:0;background:#151515}#page{height:100vh;overflow:auto;overflow-x:hidden}#phase{position:fixed;top:0;right:0;z-index:99999;background:#000;color:white;font:14px monospace;padding:6px;pointer-events:none}.fixture-rows{padding:0 24px}.fixture-spacer{height:1800px;background:#222}#episode-section{padding:50px 24px 0}${process.env.FIXTURE_CSS||''}</style></head><body><div id="phase">Preparing</div><div id="fixture"></div><script>window.__ART_EXT='${useJpeg?'.jpg':'.svg'}';window.__IDLE_MS=${process.env.FIXTURE_IDLE_MS||7000}</script><script type="module" src="/fixture.js"></script></body></html>`;
function artwork(path){
  const index=Number(path.match(/\d+/)?.[0]||0);
  if(path.includes('logo')) return '<svg xmlns="http://www.w3.org/2000/svg" width="420" height="90"><text x="12" y="68" font-size="65" fill="white" font-family="sans-serif" font-weight="bold">TITLE '+index+'</text></svg>';
  // Bottom stripes are a clear signal of whether blur actually paints.
  const hues=[['#c75b44','#edbd49'],['#398bb7','#7fd8db'],['#699e45','#e0c16b'],['#aa65c0','#ec8a9c']];
  const [a,b]=hues[index%hues.length];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="780" height="440"><defs><pattern id="p" width="24" height="24" patternUnits="userSpaceOnUse"><rect width="24" height="24" fill="${a}"/><rect width="12" height="24" fill="${b}"/></pattern></defs><rect width="780" height="440" fill="${a}"/><rect y="260" width="780" height="180" fill="url(#p)"/><circle cx="600" cy="120" r="90" fill="${b}"/><text x="570" y="140" font-size="60" fill="#fff">${index}</text></svg>`;
}
const jpegs=[];
if(useJpeg){
  // Photographic, incompressible-ish JPEGs: decoding them is real work, like TMDB backdrops.
  for(let i=0;i<4;i++){
    const file=resolve(output,'art'+i+'.jpg');
    execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i',`color=c=black:s=960x540,geq=r='128+110*sin(X/${30+i*7}+${i})':g='128+110*sin(Y/${22+i*5}+X/90)':b='128+110*sin((X+Y)/${44+i*9})',noise=alls=22:allf=t`,'-frames:v','1','-q:v','3',file]);
    jpegs.push(await readFile(file));
  }
}
let report, fixturePid;
const nativeInput = process.env.NATIVE_INPUT === '1';
const inputTool = resolve(output, 'input-tool');
const server=createServer(async(req,res)=>{
  if(req.url.startsWith('/input?')) {
    const params=new URL(req.url,'http://fixture').searchParams;
    const action=params.get('action'), x=Number(params.get('x')), y=Number(params.get('y'));
    if(!nativeInput||!fixturePid||!['press','horizontal','vertical','up'].includes(action)||!Number.isFinite(x)||!Number.isFinite(y)||x<0||y<0||x>2048||y>2048) return res.end('unavailable');
    try { const result=await promisify(execFile)(inputTool,[String(fixturePid),action,String(x),String(y)],{timeout:5000}); return res.end(result.stdout.trim()); }
    catch(error) { return res.end('unavailable: '+error.message); }
  }
  if(req.url==='/fixture.js') return res.writeHead(200,{'Content-Type':'text/javascript'}).end(js);
  if(req.url==='/episode-glass.worker.ts') return res.writeHead(200,{'Content-Type':'text/javascript'}).end(worker);
  if(req.url==='/') return res.writeHead(200,{'Content-Type':'text/html'}).end(html);
  if(req.url.startsWith('/art/') && req.url.endsWith('.jpg') && !req.url.includes('logo')) {
    await delay(80+Number(req.url.match(/\d+/)?.[0]||0)%4*120);
    return res.writeHead(200,{'Content-Type':'image/jpeg','Cache-Control':'max-age=3600'}).end(jpegs[Number(req.url.match(/\d+/)?.[0]||0)%4]);
  }
  if(req.url.startsWith('/art/')) {
    // Deterministic cold load with staggered arrival. Cache subsequent requests.
    await delay(80+Number(req.url.match(/\d+/)?.[0]||0)%4*120);
    return res.writeHead(200,{'Content-Type':'image/svg+xml','Cache-Control':'max-age=3600'}).end(artwork(req.url));
  }
  res.writeHead(404).end();
});
await new Promise(r=>server.listen(0,'127.0.0.1',r));
if(process.env.FIXTURE_BUNDLE_ONLY==='1'){server.close();console.log('Fixture bundle succeeded');process.exit(0);}
if(nativeInput) execFileSync('swiftc',['scripts/macos-artwork-input.swift','-o',inputTool],{stdio:'inherit'});
const url=`http://127.0.0.1:${server.address().port}/`;
const recording=spawn('/usr/sbin/screencapture',['-x','-v','-V','52',resolve(output,'screen.mov')],{stdio:['ignore','ignore','pipe']});
let captureError='';recording.stderr.on('data',b=>captureError+=b);
try {
  await delay(1000);
  const child=spawn('desktop/target/debug/examples/home-scroll-check',[url],{stdio:['ignore','pipe','inherit']});
  fixturePid=child.pid;
  let stdout='';child.stdout.on('data',b=>stdout+=b);
  const timeout=setTimeout(()=>child.kill(),56000);
  const result=await new Promise(r=>child.on('exit',r));clearTimeout(timeout);
  await writeFile(resolve(output,'dom.json'),stdout);
  assert.equal(result,0,'WKWebView exited before reporting');
  report=JSON.parse(stdout.trim());
  assert.ok(report.ok,report.error);
} finally {
  server.closeAllConnections();server.close();
  await new Promise(r=>{if(recording.exitCode!==null)r();else recording.once('exit',r)});
  await writeFile(resolve(output,'capture.log'),captureError);
}
const video=resolve(output,'screen.mov');
assert.ok((await readFile(video)).length>10000,'Screen recording missing');
execFileSync('ffmpeg',['-v','error','-y','-i',video,'-vf','scale=1280:-2','-c:v','libx264','-preset','fast','-crf','19',resolve(output,'screen.mp4')],{stdio:'inherit'});
console.log(JSON.stringify({ok:report.ok,frames:report.frames.length,phases:report.phases,input:report.input},null,2));
