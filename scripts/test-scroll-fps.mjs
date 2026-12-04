// Measure Home-like scrolling frame pacing in a browser or Navigator's native
// webview. Usage:
//   node scripts/test-scroll-fps.mjs <safari|chrome|edge|native> [--name label]
//     [--wheel js|native] [--surface transparent|opaque] [native flags...]
// Native flags pass through to desktop/examples/scroll-fps-check.
import assert from 'node:assert/strict';
import { spawn, execFile, execFileSync } from 'node:child_process';
import { createServer } from 'node:http';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify } from 'node:util';
import { build } from 'esbuild';
import postcss from 'postcss';
import tailwind from '@tailwindcss/postcss';

const [target, ...rest] = process.argv.slice(2);
assert.ok(['safari', 'chrome', 'edge', 'native'].includes(target), 'Choose safari, chrome, edge or native');
const option = (name, fallback) => { const i = rest.indexOf(name); return i >= 0 ? rest[i + 1] : fallback; };
const wheel = option('--wheel', 'native');
const surface = option('--surface', 'opaque');
const name = option('--name', target);
const runnerFlags = ['--name', '--wheel', '--surface', '--bundle'];
const bundled = rest.includes('--bundle');
const nativeFlags = rest.filter((arg, i) => arg.startsWith('--') && !runnerFlags.includes(arg) && !['--name', '--wheel', '--surface'].includes(rest[i - 1]));
const output = resolve(process.env.SCROLL_FPS_OUTPUT || 'scroll-fps-results');
await mkdir(output, { recursive: true });
const run = promisify(execFile);
const mac = process.platform === 'darwin';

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
};
const { outputFiles } = await build({
  entryPoints: ['scripts/test-support/scroll-fps-fixture.jsx'],
  bundle: true, platform: 'browser', format: 'esm', jsx: 'automatic', write: false, minify: true,
  outfile: 'fixture.js', external: ['/logo/*'], define: { 'process.env.NODE_ENV': '"production"' },
  plugins: [{ name: 'fixture-integrations', setup(plugin) {
    plugin.onResolve({ filter: /^@\// }, ({ path }) => Object.hasOwn(mocks, path) ? { path, namespace: 'mock' } : undefined);
    plugin.onLoad({ filter: /.*/, namespace: 'mock' }, ({ path }) => ({ contents: mocks[path], loader: 'jsx', resolveDir: process.cwd() }));
  } }],
});
const js = outputFiles.find(f => f.path.endsWith('.js')).text;
const componentCss = outputFiles.find(f => f.path.endsWith('.css'))?.text || '';
const { css: globalCss } = await postcss([tailwind()]).process(await readFile('app/globals.css', 'utf8'), { from: resolve('app/globals.css') });
const platform = target !== 'native' ? '' : mac ? 'macos' : 'windows';
// The app marks the document transparent from first paint so native video can
// show through. The opaque variant keeps the page's own background.
const htmlAttributes = [
  'class="dark"',
  platform && `data-native-platform="${platform}"`,
  surface === 'transparent' && 'data-desktop="mpv"',
].filter(Boolean).join(' ');
const html = `<!doctype html><html ${htmlAttributes}><head><meta charset="utf-8"><style>${globalCss}\n${componentCss}
body{margin:0}#page{height:100vh}.fixture-rows{padding:0 24px}
#phase{position:fixed;top:0;right:0;z-index:99999;background:#000;color:white;font:14px monospace;padding:6px;pointer-events:none}
</style></head><body><div id="phase">Running</div><div id="fixture"></div><script type="module" src="/fixture.js"></script></body></html>`;
if (process.env.SCROLL_FPS_BUNDLE_ONLY === '1') {
  console.log(`Fixture bundle succeeded (${js.length} bytes of script, ${html.length} bytes of page)`);
  process.exit(0);
}

// Textured JPEGs exercise real decode and raster cost, not flat SVG fills.
const jpegs = { poster: [], backdrop: [] };
for (let i = 0; i < 6; i++) {
  for (const [kind, size] of [['poster', '400x600'], ['backdrop', '1280x720']]) {
    const file = resolve(output, `${kind}${i}.jpg`);
    execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i',
      `color=c=black:s=${size},geq=r='128+110*sin(X/${23 + i * 7}+${i})':g='128+110*sin(Y/${19 + i * 5}+X/70)':b='128+110*sin((X+Y)/${37 + i * 9})',noise=alls=24:allf=t`,
      '-frames:v', '1', '-q:v', '3', file]);
    jpegs[kind].push(await readFile(file));
  }
}
const logo = i => `<svg xmlns="http://www.w3.org/2000/svg" width="420" height="90"><text x="12" y="68" font-size="65" fill="white" font-family="sans-serif" font-weight="bold">TITLE ${i}</text></svg>`;

const inputTool = mac ? resolve(output, 'scroll-input') : null;
if (mac) execFileSync('swiftc', ['-O', 'scripts/scroll-fps-input.swift', '-o', inputTool], { stdio: 'inherit' });
async function postInput(action, x, y, dpr) {
  if (!['flick-down', 'flick-up'].includes(action) || ![x, y].every(Number.isFinite)) return 'invalid';
  try {
    const { stdout } = mac
      ? await run(inputTool, [action, String(x), String(y)], { timeout: 10_000 })
      : await run('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', 'scripts/scroll-fps-input.ps1',
        action, String(Math.round(x * dpr)), String(Math.round(y * dpr))], { timeout: 15_000 });
    return stdout.trim();
  } catch (error) { return 'unavailable: ' + error.message; }
}

let posted;
const reported = new Promise(resolve => { posted = resolve; });
const server = createServer(async (req, res) => {
  const url = new URL(req.url, 'http://fixture');
  if (url.pathname === '/report' && req.method === 'POST') {
    let body = ''; for await (const chunk of req) body += chunk;
    try { posted(JSON.parse(body)); } catch { /* Ignore a malformed report. */ }
    return res.end('ok');
  }
  if (url.pathname === '/input') {
    const p = url.searchParams;
    return res.end(await postInput(p.get('action'), Number(p.get('x')), Number(p.get('y')), Number(p.get('dpr')) || 1));
  }
  if (url.pathname === '/fixture.js') return res.writeHead(200, { 'Content-Type': 'text/javascript' }).end(js);
  if (url.pathname === '/') return res.writeHead(200, { 'Content-Type': 'text/html' }).end(html);
  const art = url.pathname.match(/^\/art\/(poster|backdrop|logo)(\d+)\.(jpg|svg)$/);
  if (art) {
    const index = Number(art[2]);
    // Staggered cold arrival, then cached, as from the artwork CDN.
    await delay(40 + index % 5 * 30);
    const headers = { 'Cache-Control': 'max-age=3600' };
    if (art[1] === 'logo') return res.writeHead(200, { ...headers, 'Content-Type': 'image/svg+xml' }).end(logo(index));
    return res.writeHead(200, { ...headers, 'Content-Type': 'image/jpeg' }).end(jpegs[art[1]][index % 6]);
  }
  res.writeHead(404).end();
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const pageUrl = `http://127.0.0.1:${server.address().port}/?wheel=${wheel}`;

async function webdriver(driverPath, args, capabilities) {
  const port = 48000 + Math.floor(Math.random() * 1000);
  const driver = spawn(driverPath, [`--port=${port}`, ...args], { stdio: 'ignore' });
  const call = async (path, method = 'GET', body) => {
    const response = await fetch(`http://127.0.0.1:${port}${path}`, {
      method, signal: AbortSignal.timeout(30_000), headers: { 'Content-Type': 'application/json' },
      body: body && JSON.stringify(body),
    });
    const result = await response.json();
    assert.ok(response.ok, JSON.stringify(result));
    return result.value;
  };
  let session;
  try {
    for (let attempt = 0; ; attempt++) {
      try { await call('/status'); break; } catch (error) { if (attempt > 60 || driver.exitCode !== null) throw error; await delay(250); }
    }
    session = '/session/' + (await call('/session', 'POST', { capabilities: { alwaysMatch: capabilities } })).sessionId;
    await call(session + '/window/rect', 'POST', { x: 60, y: 60, width: 1100, height: 860 });
    await call(session + '/url', 'POST', { url: pageUrl });
    for (let attempt = 0; attempt < 480; attempt++) {
      const report = await call(session + '/execute/sync', 'POST', { script: 'return window.scrollFpsReport || null', args: [] });
      if (report) return report;
      await delay(250);
    }
    throw Error(`${target} did not finish the fixture`);
  } finally {
    try { if (session) await call(session, 'DELETE'); } finally { driver.kill(); }
  }
}

const driverDir = variable => process.env[variable] ? resolve(process.env[variable], process.platform === 'win32' ? (variable === 'EDGEWEBDRIVER' ? 'msedgedriver.exe' : 'chromedriver.exe') : 'chromedriver') : null;
const targets = {
  // A WebDriver session blocks real input in Safari, so open a normal window.
  async safari() {
    await run('open', ['-a', 'Safari', pageUrl]);
    try {
      return await Promise.race([reported, delay(240_000).then(() => { throw Error('Safari did not finish the fixture'); })]);
    } finally { await run('pkill', ['-x', 'Safari']).catch(() => {}); }
  },
  chrome: () => webdriver(driverDir('CHROMEWEBDRIVER') || 'chromedriver', [], { browserName: 'chrome', 'goog:chromeOptions': { args: ['--no-first-run', '--disable-search-engine-choice-screen'] } }),
  edge: () => webdriver(driverDir('EDGEWEBDRIVER') || 'msedgedriver', [], { browserName: 'MicrosoftEdge', 'ms:edgeOptions': { args: ['--no-first-run'] } }),
  async native() {
    const binary = resolve('desktop/target/debug/examples', mac ? 'scroll-fps-check' : 'scroll-fps-check.exe');
    if (bundled) {
      // Launch Services activates a bundled app the way Finder opens Navigator.
      // A binary spawned from a script stays in the background on macOS.
      const app = resolve(output, 'ScrollFps.app');
      await mkdir(resolve(app, 'Contents/MacOS'), { recursive: true });
      await writeFile(resolve(app, 'Contents/MacOS/scroll-fps-check'), await readFile(binary), { mode: 0o755 });
      await writeFile(resolve(app, 'Contents/Info.plist'), `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>app.navigator.scroll-fps</string>
<key>CFBundleExecutable</key><string>scroll-fps-check</string>
<key>CFBundleName</key><string>ScrollFps</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>NSHighResolutionCapable</key><true/>
<key>NSPrincipalClass</key><string>NSApplication</string>
</dict></plist>`);
      const stdoutFile = resolve(output, `${name}.stdout`);
      const launched = run('open', ['-n', '-W', '--stdout', stdoutFile, app, '--args', pageUrl, ...nativeFlags], { timeout: 240_000 });
      const report = await Promise.race([reported, launched.then(() => delay(2000)).then(() => { throw Error('The bundled app exited before reporting'); })]);
      await launched.catch(() => {});
      const native = (await readFile(stdoutFile, 'utf8').catch(() => '')).split('\n').find(line => line.startsWith('NATIVE '));
      report.nativeInfo = native ? JSON.parse(native.slice(7)) : null;
      return report;
    }
    const child = spawn(binary, [pageUrl, ...nativeFlags], { stdio: ['ignore', 'pipe', 'inherit'] });
    let stdout = ''; child.stdout.on('data', b => stdout += b);
    const timer = setTimeout(() => child.kill(), 120_000);
    const code = await new Promise(r => child.on('exit', r)); clearTimeout(timer);
    assert.equal(code, 0, 'The native webview exited before reporting:\n' + stdout);
    const lines = stdout.trim().split('\n');
    const native = lines.find(line => line.startsWith('NATIVE '));
    const report = JSON.parse(lines.at(-1));
    report.nativeInfo = native ? JSON.parse(native.slice(7)) : null;
    return report;
  },
};

try {
  const report = { name, target, platform: process.platform, wheel, surface, nativeFlags, ...await targets[target]() };
  await writeFile(resolve(output, `${name}.json`), JSON.stringify(report, null, 2));
  assert.equal(report.ok, true, report.error);
  console.log(JSON.stringify({ name, inputs: report.inputs, results: report.results, nativeInfo: report.nativeInfo }, null, 2));
} finally { server.closeAllConnections(); server.close(); }
